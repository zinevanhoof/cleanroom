package com.zinevanhoof.cleanroom.api.action;

import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.zinevanhoof.cleanroom.action.Part;
import org.jspecify.annotations.Nullable;

/**
 * One part of an action's input, by its kind ({@code "kind"}): the cells with some values in one column, or a range of
 * rows and columns. Sent in drafts and previews, and answered in {@link ActionResponse}.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
	@JsonSubTypes.Type(value = ActionPart.Matching.class, name = "MATCHING"),
	@JsonSubTypes.Type(value = ActionPart.Range.class, name = "RANGE")
})
public sealed interface ActionPart {

	Part toPart();

	/**
	 * Every cell of a column whose trimmed (VARCHAR) or string value is one of {@code values}, and with {@code blanks}
	 * every VARCHAR cell that is empty after trimming.
	 *
	 * @param column the column's name, checked against the version it is used on
	 * @param from   where the values came from
	 */
	record Matching(int position, String column, List<String> values, boolean blanks, Source from) implements ActionPart {

		@Override
		public Part toPart() {
			return new Part.Matching(position, column, values, blanks,
					from == null ? null : new Part.Source(from.kind(), from.scanId()));
		}
	}

	/**
	 * Rows {@code rows} of {@code version} in the columns {@code columns}; whole columns without rows, whole rows
	 * without columns.
	 */
	record Range(@Nullable Integer version, @Nullable Rows rows, @Nullable List<ColumnRef> columns) implements ActionPart {

		@Override
		public Part toPart() {
			return new Part.Range(version, rows == null ? null : new Part.Rows(rows.from(), rows.to()),
					columns == null ? null : columns.stream()
						.map(column -> column == null ? null : new Part.ColumnRef(column.position(), column.name()))
						.toList());
		}
	}

	/** @param scanId the scan, for values from a scan */
	record Source(Part.SourceKind kind, @Nullable UUID scanId) {
	}

	/** Row numbers from 0, both ends included. */
	record Rows(long from, long to) {
	}

	record ColumnRef(int position, String name) {
	}

	static ActionPart from(Part part) {
		return switch (part) {
			case Part.Matching values -> new Matching(values.position(), values.column(), values.values(), values.blanks(),
					values.from() == null ? null : new Source(values.from().kind(), values.from().scanId()));
			case Part.Range range -> new Range(range.version(),
					range.rows() == null ? null : new Rows(range.rows().from(), range.rows().to()),
					range.columns() == null ? null
							: range.columns().stream().map(column -> new ColumnRef(column.position(), column.name())).toList());
		};
	}

}
