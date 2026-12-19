package com.zinevanhoof.cleanroom.action;

import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.jspecify.annotations.Nullable;

/**
 * One part of what an action works on (its input); an action's input is a list of them, each from its own source: a
 * scan's result, a selection in the grid, or values the user typed. Stored as JSON in the action's params with the
 * part's kind as {@code "kind"}.
 * <p>
 * Some parts follow the data: they name columns (checked by position and name) and values, so they mean the same cells
 * on a later version as long as those columns are still there. Others are bound to the version they were made on
 * ({@link #boundToVersion}): a scan's values (what it found may have changed since), and rows (rowids change when a
 * version rewrites the table). An action can only use those while that version is current.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
	@JsonSubTypes.Type(value = Part.Matching.class, name = "MATCHING"),
	@JsonSubTypes.Type(value = Part.Range.class, name = "RANGE")
})
public sealed interface Part {

	/** Most parts one input may have. */
	int MAX_PARTS = 100;

	/** Whether it can only be used on the version it was made on. */
	boolean boundToVersion();

	/** Where a part came from. */
	enum SourceKind {
		/** Picked from a scan's result ({@code scanId}); bound to the version the scan looked at. */
		SCAN,
		/** Picked in the grid ("every cell with this value"). */
		GRID,
		/** Typed by the user. */
		TYPED
	}

	/** @param scanId the scan, for {@link SourceKind#SCAN} */
	record Source(SourceKind kind, @Nullable UUID scanId) {
	}

	/**
	 * Every cell of one column whose trimmed (VARCHAR) or string value is one of {@code values}, and, with
	 * {@code blanks}, every VARCHAR cell that is empty after trimming.
	 *
	 * @param column the column's name, so a later version can tell it is still the same column
	 */
	record Matching(int position, String column, List<String> values, boolean blanks, Source from) implements Part {

		/** Most values one part may have. */
		public static final int MAX_VALUES = 200;

		/** Longest value that may be chosen. */
		public static final int MAX_VALUE_LENGTH = 1000;

		@Override
		public boolean boundToVersion() {
			return from != null && from.kind() == SourceKind.SCAN;
		}
	}

	/**
	 * A rectangle of the grid: rows {@code rows} (of {@code version}) of the columns {@code columns}. Without rows it is
	 * whole columns, which follow the data; without columns it is whole rows.
	 *
	 * @param version the version whose row numbers {@code rows} are; needed with rows
	 */
	record Range(@Nullable Integer version, @Nullable Rows rows, @Nullable List<ColumnRef> columns) implements Part {

		@Override
		public boolean boundToVersion() {
			return rows != null;
		}
	}

	/** Row numbers of a version, from 0, both ends included. */
	record Rows(long from, long to) {
	}

	/** A column by position, with its name to check it is still the same column. */
	record ColumnRef(int position, String name) {
	}

}
