package com.zinevanhoof.cleanroom.version;

import java.util.List;

/**
 * What is in one column of one version of a dataset: statistics about its values. What the column is (its name and
 * type) is the {@code LakeColumn} at the same position. Stored as JSON in its {@link DatasetVersion}.
 *
 * @param blankCount   VARCHAR only: non-null values that are empty after trimming
 * @param sampleValues the most common values
 * @param shapes       the most common value shapes, most common first
 * @param shapeCount   distinct shapes in total (more than {@code shapes} holds when the column has many)
 */
public record ColumnProfile(int position, long nullCount, long blankCount, long distinctCount,
		List<String> sampleValues, List<Shape> shapes, long shapeCount, List<ValueCluster> valueClusters) {

	/**
	 * Values that look alike: upper-case letters as A, other letters as a, digits as 9, everything else kept.
	 *
	 * @param shape          e.g. {@code 9999-99-99}
	 * @param count          values with this shape
	 * @param distinctValues distinct values with this shape
	 * @param examples       its most common values
	 */
	public record Shape(String shape, long count, long distinctValues, List<String> examples) {
	}

	/** Spellings of what is probably one value, e.g. Belgium / belgium / Belgie. */
	public record ValueCluster(String canonical, long totalCount, List<Variant> variants) {
	}

	/** @param similarity Jaro-Winkler similarity (0..1) of this variant's normalized form to the canonical one's */
	public record Variant(String value, long count, double similarity) {
	}

}
