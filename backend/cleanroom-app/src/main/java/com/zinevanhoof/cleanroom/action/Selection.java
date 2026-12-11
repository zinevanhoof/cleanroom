package com.zinevanhoof.cleanroom.action;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.web.ApiException;
import org.springframework.http.HttpStatus;

/**
 * What an action works on: part of its params ({@link ActionParams#selection}). A scan's result is one place a
 * selection comes from: the user picks from it, and the action records the scan ({@code action.scan_id}).
 * <p>
 * Each kind of selection says whether it still means the same thing on a later version than the scan's
 * ({@link #conflict}). Values, mappings and columns name columns by position, so they still fit while those positions
 * hold the same columns. Rows (when they are added) name rowids, which a rewrite ({@code LakeRewrite}) changes, so
 * they will only fit the scan's own version.
 */
public sealed interface Selection {

	/** The positions of the columns it touches. */
	List<Integer> positions();

	/**
	 * Why the selection, made on the scan's version, no longer fits the current one; empty when it does.
	 *
	 * @param scanned the version the scan looked at
	 * @param current the dataset's current version, which the action is applied to
	 */
	Optional<String> conflict(DatasetVersion scanned, DatasetVersion current);

	/**
	 * Cells by value, per column: those whose trimmed (VARCHAR) or string value is one of {@code values}, and, with
	 * {@code blanks}, VARCHAR cells that are empty after trimming.
	 */
	record Values(List<ColumnValues> columns) implements Selection {

		/** Most values one column may have in one selection. */
		public static final int MAX_VALUES = 200;

		/** Longest value that may be chosen. */
		public static final int MAX_VALUE_LENGTH = 1000;

		/**
		 * @param values cells whose trimmed (VARCHAR) or string value is one of these
		 * @param blanks also VARCHAR cells that are empty after trimming
		 */
		public record ColumnValues(int position, List<String> values, boolean blanks) {
		}

		@Override
		public List<Integer> positions() {
			return columns.stream().map(ColumnValues::position).toList();
		}

		/**
		 * Checks it against the version it is applied to; throws a 400 {@code ApiException} when it names unknown or
		 * repeated columns, has too many or too long values, or selects nothing.
		 */
		public void check(DatasetVersion current) {
			if (columns == null)
				throw invalid("Choose the columns to change");
			Map<Integer, LakeColumn> known = current.getColumns().stream()
				.collect(Collectors.toMap(LakeColumn::position, Function.identity()));
			Set<Integer> seen = new HashSet<>();
			boolean selectsSomething = false;
			for (ColumnValues column : columns) {
				LakeColumn target = known.get(column.position());
				if (target == null || !seen.add(column.position()))
					throw invalid("Unknown or repeated column position " + column.position());
				if (column.values() == null || column.values().size() > MAX_VALUES)
					throw invalid("A column may have at most %d values".formatted(MAX_VALUES));
				for (String value : column.values())
					if (value == null || value.isEmpty() || value.length() > MAX_VALUE_LENGTH)
						throw invalid("Values must be 1 to %d characters".formatted(MAX_VALUE_LENGTH));
				selectsSomething |= !column.values().isEmpty() || column.blanks() && target.isText();
			}
			if (!selectsSomething)
				throw invalid("Choose at least one value");
		}

		/** Values are matched by column position, so every chosen position must hold the same column (name and type). */
		@Override
		public Optional<String> conflict(DatasetVersion scanned, DatasetVersion current) {
			for (int position : positions()) {
				LakeColumn then = column(scanned, position);
				LakeColumn now = column(current, position);
				if (then == null || now == null || !then.name().equals(now.name()) || !then.type().equals(now.type()))
					return Optional.of("Column %s changed since this scan".formatted(then == null ? "#" + position : then.name()));
			}
			return Optional.empty();
		}

		private static LakeColumn column(DatasetVersion version, int position) {
			List<LakeColumn> columns = version.getColumns();
			return position >= 0 && position < columns.size() ? columns.get(position) : null;
		}
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "invalid_request", message);
	}

}
