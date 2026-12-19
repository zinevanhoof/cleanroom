package com.zinevanhoof.cleanroom.action.setvalue;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.zinevanhoof.cleanroom.action.Part;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.scan.Scan;
import com.zinevanhoof.cleanroom.scan.ScanRepository;
import com.zinevanhoof.cleanroom.scan.ScanStatus;
import com.zinevanhoof.cleanroom.storage.LakeReader;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * What is wrong with a SET_VALUE input and value on one version: applying refuses the first problem, the preview shows
 * them all next to the draft.
 */
@Component
@RequiredArgsConstructor
public class SetValueChecks {

	/** The input or value cannot be applied as it is. */
	public static final String INVALID = "invalid_request";

	/** A part was made on another version than this one (see {@link Part#boundToVersion}), or its column changed. */
	public static final String STALE = "stale_input";

	private final ScanRepository scans;

	private final LakeReader lake;

	/**
	 * @param code    {@link #INVALID} or {@link #STALE}
	 * @param part    the index of the part it is about; null when it is about the whole input or the value
	 */
	public record Problem(String code, String message, @Nullable Integer part) {

		public ApiException toException() {
			return new ApiException(code.equals(STALE) ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST, code, message);
		}
	}

	/**
	 * @param needValue whether a missing value is a problem (when applying, not while previewing the input)
	 */
	public List<Problem> problems(UUID datasetId, DatasetVersion version, SetValueParams params, boolean needValue) {
		List<Problem> problems = new ArrayList<>();
		List<Part> parts = params.parts();
		if (parts.isEmpty())
			problems.add(new Problem(INVALID, "Choose what to change", null));
		if (parts.size() > Part.MAX_PARTS)
			problems.add(new Problem(INVALID, "Use at most %d parts".formatted(Part.MAX_PARTS), null));
		Map<UUID, Optional<Scan>> scansById = new HashMap<>();
		for (int index = 0; index < parts.size(); index++) {
			Part part = parts.get(index);
			Optional<Problem> problem = switch (part) {
				case null -> invalid("This part is empty");
				case Part.Matching values -> values(datasetId, version, values, scansById);
				case Part.Range range -> range(version, range);
			};
			int at = index;
			problem.ifPresent(found -> problems.add(new Problem(found.code(), found.message(), at)));
		}
		List<Integer> usable = usable(problems, version, parts);
		List<Part> usableParts = new ArrayList<>();
		for (int index : usable)
			usableParts.add(parts.get(index));
		List<LakeColumn> targeted = new ArrayList<>();
		for (int position : SetValueInput.positions(version, usableParts))
			targeted.add(version.column(position));
		value(params.newValue(), targeted, needValue).ifPresent(problems::add);
		return problems;
	}

	/**
	 * The indexes of the parts the SQL can be built from on this version: those without an {@link #INVALID} problem
	 * whose columns are all there. A {@link #STALE} part whose columns are there still counts, so the preview shows it.
	 */
	public static List<Integer> usable(List<Problem> problems, DatasetVersion version, List<Part> parts) {
		Set<Integer> broken = new HashSet<>();
		for (Problem problem : problems)
			if (problem.part() != null && problem.code().equals(INVALID))
				broken.add(problem.part());
		List<Integer> usable = new ArrayList<>();
		for (int index = 0; index < parts.size(); index++)
			if (!broken.contains(index) && columnsExist(version, parts.get(index)))
				usable.add(index);
		return usable;
	}

	private static boolean columnsExist(DatasetVersion version, @Nullable Part part) {
		int count = version.getColumns().size();
		return switch (part) {
			case null -> false;
			case Part.Matching values -> values.position() >= 0 && values.position() < count;
			case Part.Range range -> range.columns() == null
					|| range.columns().stream().allMatch(ref -> ref != null && ref.position() >= 0 && ref.position() < count);
		};
	}

	private Optional<Problem> values(UUID datasetId, DatasetVersion version, Part.Matching values,
			Map<UUID, Optional<Scan>> scansById) {
		Optional<Problem> column = column(version, values.position(), values.column());
		if (column.isPresent())
			return column;
		LakeColumn target = version.column(values.position());
		List<String> chosen = values.values();
		if (chosen == null || chosen.size() > Part.Matching.MAX_VALUES)
			return invalid("Column %s: choose at most %d values".formatted(target.name(), Part.Matching.MAX_VALUES));
		for (String value : chosen)
			if (value == null || value.isEmpty() || value.length() > Part.Matching.MAX_VALUE_LENGTH)
				return invalid("Column %s: values must be 1 to %d characters".formatted(target.name(), Part.Matching.MAX_VALUE_LENGTH));
		if (chosen.isEmpty() && !(values.blanks() && target.isText()))
			return invalid("Column %s: choose at least one value".formatted(target.name()));
		Part.Source from = values.from();
		if (from == null || from.kind() == null)
			return invalid("Say where the values of column %s came from".formatted(target.name()));
		if (from.kind() != Part.SourceKind.SCAN)
			return Optional.empty();
		if (from.scanId() == null)
			return invalid("Values from a scan need the scan");
		Optional<Scan> scan = scansById.computeIfAbsent(from.scanId(),
				id -> scans.findByIdAndDatasetId(id, datasetId));
		if (scan.isEmpty() || scan.get().getStatus() == ScanStatus.DISCARDED)
			return stale("The scan the values of column %s came from was closed. Scan again.".formatted(target.name()));
		if (scan.get().getStatus() != ScanStatus.SCANNED)
			return stale("The scan the values of column %s came from is not finished".formatted(target.name()));
		if (!scan.get().covers(values.position()))
			return invalid("Column %s was not part of its scan".formatted(target.name()));
		if (!scan.get().isUsableOn(version.getNumber()))
			return stale("The values of column %s come from a scan of version %d; this is version %d. Scan again."
				.formatted(target.name(), scan.get().getBaseVersion(), version.getNumber()));
		return Optional.empty();
	}

	private static Optional<Problem> range(DatasetVersion version, Part.Range range) {
		if (range.rows() == null && range.columns() == null)
			return invalid("Choose rows, columns or both");
		if (range.columns() != null) {
			if (range.columns().isEmpty())
				return invalid("Choose at least one column");
			Set<Integer> seen = new HashSet<>();
			for (Part.ColumnRef ref : range.columns()) {
				if (ref == null || !seen.add(ref.position()))
					return invalid("Unknown or repeated column");
				Optional<Problem> column = column(version, ref.position(), ref.name());
				if (column.isPresent())
					return column;
			}
		}
		Part.Rows rows = range.rows();
		if (rows == null)
			return Optional.empty();
		long rowCount = version.getSnapshot().rowCount();
		if (rows.from() < 0 || rows.to() < rows.from() || rows.to() >= rowCount)
			return invalid("Rows %d to %d are not in this version, which has %d rows".formatted(rows.from() + 1,
					rows.to() + 1, rowCount));
		if (range.version() == null)
			return invalid("Rows need the version they were picked on");
		if (range.version() != version.getNumber())
			return stale("Rows %d to %d were picked on version %d; this is version %d. Select them again."
				.formatted(rows.from() + 1, rows.to() + 1, range.version(), version.getNumber()));
		return Optional.empty();
	}

	/** The column must still be at this position with this name. */
	private static Optional<Problem> column(DatasetVersion version, int position, @Nullable String name) {
		if (position < 0 || position >= version.getColumns().size())
			return name == null ? invalid("Unknown column position " + position)
					: stale("Column %s is not in this version".formatted(name));
		LakeColumn column = version.column(position);
		if (name == null)
			return invalid("Name the column at position " + position);
		if (!column.name().equals(name))
			return stale("Column %s changed since it was picked (it is now %s)".formatted(name, column.name()));
		return Optional.empty();
	}

	private Optional<Problem> value(SetValueParams.@Nullable NewValue value, List<LakeColumn> targeted, boolean needValue) {
		if (value == null || value.kind() == null)
			return needValue ? invalid("Choose the value to set") : Optional.empty();
		switch (value.kind()) {
			case NULL -> {
				return Optional.empty();
			}
			case BLANK -> {
				List<String> typed = targeted.stream().filter(column -> !column.isText())
					.map(column -> "%s (%s)".formatted(column.name(), column.type()))
					.toList();
				return typed.isEmpty() ? Optional.empty()
						: invalid("Blank text only fits text columns: " + String.join(", ", typed));
			}
			case TEXT -> {
				String text = value.text();
				if (text == null || text.isEmpty() || text.length() > Part.Matching.MAX_VALUE_LENGTH)
					return invalid("The value must be 1 to %d characters".formatted(Part.Matching.MAX_VALUE_LENGTH));
				for (LakeColumn column : targeted)
					if (!column.isText() && !castable(text, column))
						return invalid("'%s' is not a valid %s for column %s".formatted(text, column.type(), column.name()));
				return Optional.empty();
			}
		}
		return Optional.empty();
	}

	private boolean castable(String value, LakeColumn column) {
		try {
			return lake.castable(value, column.type());
		}
		catch (SQLException e) {
			throw new IllegalStateException("Could not check '%s' against %s".formatted(value, column.type()), e);
		}
	}

	private static Optional<Problem> invalid(String message) {
		return Optional.of(new Problem(INVALID, message, null));
	}

	private static Optional<Problem> stale(String message) {
		return Optional.of(new Problem(STALE, message, null));
	}

}
