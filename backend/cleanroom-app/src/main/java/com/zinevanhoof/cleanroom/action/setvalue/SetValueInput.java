package com.zinevanhoof.cleanroom.action.setvalue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.zinevanhoof.cleanroom.action.Part;
import com.zinevanhoof.cleanroom.duckdb.CellMatch;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeUpdates.SqlValue;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import org.jspecify.annotations.Nullable;

/** The cells an input selects on one version, per column, as SQL conditions ({@link CellMatch}). */
public final class SetValueInput {

	private SetValueInput() {
	}

	/**
	 * Per column (in column order), the cells the parts select on this version. The parts must have been checked
	 * against it ({@link SetValueChecks}); parts that were not are left out by the caller.
	 */
	public static Map<LakeColumn, CellMatch> matches(DatasetVersion version, List<Part> parts) {
		Map<Integer, List<CellMatch>> byPosition = new TreeMap<>();
		long first = version.getSnapshot().firstRowId();
		for (Part part : parts) {
			switch (part) {
				case Part.Matching values -> byPosition.computeIfAbsent(values.position(), p -> new ArrayList<>())
					.add(CellMatch.values(version.column(values.position()), values.values(), values.blanks()));
				case Part.Range range -> {
					CellMatch rows = range.rows() == null ? CellMatch.all()
							: CellMatch.rowids(first + range.rows().from(), first + range.rows().to());
					List<Integer> positions = range.columns() == null
							? version.getColumns().stream().map(LakeColumn::position).toList()
							: range.columns().stream().map(Part.ColumnRef::position).toList();
					for (int position : positions)
						byPosition.computeIfAbsent(position, p -> new ArrayList<>()).add(rows);
				}
			}
		}
		Map<LakeColumn, CellMatch> matches = new LinkedHashMap<>();
		byPosition.forEach((position, columnMatches) -> matches.put(version.column(position), CellMatch.anyOf(columnMatches)));
		return matches;
	}

	/** The positions of the columns the parts touch on this version, in column order. */
	public static List<Integer> positions(DatasetVersion version, List<Part> parts) {
		return matches(version, parts).keySet().stream().map(LakeColumn::position).toList();
	}

	/** What a column's cells are set to; null when there is no value yet. */
	public static @Nullable SqlValue sqlValue(LakeColumn column, SetValueParams.@Nullable NewValue value) {
		if (value == null || value.kind() == null)
			return null;
		return switch (value.kind()) {
			case NULL -> SqlValue.NULL;
			case BLANK -> SqlValue.BLANK;
			case TEXT -> value.text() == null ? null : SqlValue.text(column, value.text());
		};
	}

}
