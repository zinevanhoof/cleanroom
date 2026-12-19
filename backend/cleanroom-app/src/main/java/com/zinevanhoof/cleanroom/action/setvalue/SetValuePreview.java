package com.zinevanhoof.cleanroom.action.setvalue;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.zinevanhoof.cleanroom.action.Part;
import com.zinevanhoof.cleanroom.action.setvalue.SetValueChecks.Problem;
import com.zinevanhoof.cleanroom.api.action.PreviewResponse;
import com.zinevanhoof.cleanroom.duckdb.CellMatch;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.duckdb.LakeUpdates.SqlValue;
import com.zinevanhoof.cleanroom.storage.LakeReader;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * What a SET_VALUE input selects on a version and what its value would change, read through the API's read-only lake
 * connection: counts per column and per part, the first rows with selected cells, and the problems that would keep it
 * from being applied. Parts with a problem that makes them unreadable (unknown columns, rows outside the version) are
 * left out of the counts.
 */
@Component
@RequiredArgsConstructor
public class SetValuePreview {

	/** Rows with selected cells that a preview shows. */
	static final int SAMPLE_ROWS = 20;

	private final SetValueChecks checks;

	private final LakeReader lake;

	public PreviewResponse preview(UUID datasetId, DatasetVersion version, SetValueParams params) {
		List<Problem> problems = checks.problems(datasetId, version, params, false);
		List<Part> parts = params.parts();
		List<Part> usable = new ArrayList<>();
		List<Integer> usableIndexes = SetValueChecks.usable(problems, version, parts);
		for (int index : usableIndexes)
			usable.add(parts.get(index));
		boolean valueUsable = params.newValue() != null && problems.stream().noneMatch(problem -> problem.part() == null);

		Map<LakeColumn, CellMatch> matches = SetValueInput.matches(version, usable);
		List<LakeReader.PreviewColumn> columns = new ArrayList<>();
		matches.forEach((column, match) -> {
			SqlValue value = valueUsable ? SetValueInput.sqlValue(column, params.newValue()) : null;
			columns.add(new LakeReader.PreviewColumn(column, match, value == null ? null : value.differs(column)));
		});
		// A part's own count: SQL for values, arithmetic for ranges.
		List<CellMatch> valueMatches = new ArrayList<>();
		for (Part part : usable)
			if (part instanceof Part.Matching values)
				valueMatches.add(CellMatch.values(version.column(values.position()), values.values(), values.blanks()));

		LakeReader.Preview read;
		try {
			read = lake.preview(LakeTable.of(datasetId), version.getSnapshot(), columns, valueMatches, SAMPLE_ROWS);
		}
		catch (SQLException e) {
			throw new IllegalStateException("Could not preview version " + version.getNumber() + " of dataset " + datasetId, e);
		}

		List<@Nullable Long> partCounts = new ArrayList<>();
		for (int index = 0; index < parts.size(); index++)
			partCounts.add(null);
		int valueIndex = 0;
		for (int i = 0; i < usable.size(); i++) {
			long count = switch (usable.get(i)) {
				case Part.Matching _ -> read.counts().get(valueIndex++);
				case Part.Range range -> cells(version, range);
			};
			partCounts.set(usableIndexes.get(i), count);
		}

		List<PreviewResponse.Column> columnResponses = new ArrayList<>();
		for (int i = 0; i < columns.size(); i++) {
			LakeColumn column = columns.get(i).column();
			columnResponses.add(new PreviewResponse.Column(column.position(), column.name(), column.type(),
					read.selected().get(i), read.changed().get(i)));
		}
		return new PreviewResponse(version.getNumber(), columnResponses,
				read.samples().stream()
					.map(row -> new PreviewResponse.SampleRow(row.row(), row.cells().stream()
						.map(cell -> new PreviewResponse.SampleCell(cell.position(), cell.before()))
						.toList()))
					.toList(),
				problems.stream().map(problem -> new PreviewResponse.Problem(problem.code(), problem.message(), problem.part())).toList(),
				partCounts);
	}

	/** How many cells a range covers. */
	private static long cells(DatasetVersion version, Part.Range range) {
		long rows = range.rows() == null ? version.getSnapshot().rowCount() : range.rows().to() - range.rows().from() + 1;
		long columns = range.columns() == null ? version.getColumns().size() : range.columns().size();
		return rows * columns;
	}

}
