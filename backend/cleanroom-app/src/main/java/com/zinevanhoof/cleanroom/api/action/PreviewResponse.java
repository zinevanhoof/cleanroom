package com.zinevanhoof.cleanroom.api.action;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * What an input selects on one version, and what setting the value would change.
 *
 * @param version  the version it looked at
 * @param columns  per touched column, in column order
 * @param samples  the first rows with a selected cell, with those cells' current values
 * @param problems what keeps the input and value from being applied to this version
 * @param parts    per part (in the order sent), how many cells it selects; null for a part with a problem
 */
public record PreviewResponse(int version, List<Column> columns, List<SampleRow> samples, List<Problem> problems,
		List<@Nullable Long> parts) {

	/**
	 * @param selected how many of its cells the input selects
	 * @param changed  how many of those do not have the value yet; null without a value
	 */
	public record Column(int position, String name, String dataType, long selected, @Nullable Long changed) {
	}

	/** @param row the row number in the version (from 0) */
	public record SampleRow(long row, List<SampleCell> cells) {
	}

	/** @param before the cell's current value in string form; null for NULL */
	public record SampleCell(int position, @Nullable String before) {
	}

	/**
	 * @param error {@code invalid_request} or {@code stale_input}, as the error applying would give
	 * @param part  the index of the part it is about; null for the whole input or the value
	 */
	public record Problem(String error, String message, @Nullable Integer part) {
	}

}
