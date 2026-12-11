package com.zinevanhoof.cleanroom.api.version;

import java.util.List;

import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import com.zinevanhoof.cleanroom.version.DatasetVersion;

/**
 * One column of one version's profile ({@code GET /api/datasets/{id}/profile} answers one per column).
 *
 * @param dataType      the column's type in the lake (the upload's own type; CSV columns are VARCHAR)
 * @param blankCount    VARCHAR only: values that are empty after trimming
 * @param sampleValues  the most common values
 * @param shapes        the most common value shapes, most common first
 * @param shapeCount    distinct shapes in total
 * @param valueClusters spelling variants of the same value, most common first
 */
public record ColumnProfileResponse(int version, int position, String name, String dataType, long rowCount, long nullCount,
		long blankCount, long distinctCount, List<String> sampleValues, List<Shape> shapes, long shapeCount,
		List<ValueCluster> valueClusters) {

	/**
	 * Values that look alike: upper-case letters as A, other letters as a, digits as 9, everything else kept.
	 *
	 * @param shape          e.g. {@code 9999-99-99}
	 * @param count          values with this shape
	 * @param distinctValues distinct values with this shape
	 * @param examples       its most common values
	 */
	public record Shape(String shape, long count, long distinctValues, List<String> examples) {

		static Shape from(ColumnProfile.Shape shape) {
			return new Shape(shape.shape(), shape.count(), shape.distinctValues(), shape.examples());
		}
	}

	/** Spellings of what is probably one value, e.g. Belgium / belgium / Belgie. */
	public record ValueCluster(String canonical, long totalCount, List<Variant> variants) {

		static ValueCluster from(ColumnProfile.ValueCluster cluster) {
			return new ValueCluster(cluster.canonical(), cluster.totalCount(),
					cluster.variants().stream().map(Variant::from).toList());
		}
	}

	/** @param similarity Jaro-Winkler similarity (0..1) of this variant's normalized form to the canonical one's */
	public record Variant(String value, long count, double similarity) {

		static Variant from(ColumnProfile.Variant variant) {
			return new Variant(variant.value(), variant.count(), variant.similarity());
		}
	}

	/** @param version must have its profiles loaded */
	public static ColumnProfileResponse from(DatasetVersion version, LakeColumn column) {
		ColumnProfile profile = version.getProfiles().get(column.position());
		return new ColumnProfileResponse(version.getNumber(), column.position(), column.name(), column.type(),
				version.getSnapshot().rowCount(), profile.nullCount(), profile.blankCount(), profile.distinctCount(),
				profile.sampleValues(), profile.shapes().stream().map(Shape::from).toList(), profile.shapeCount(),
				profile.valueClusters().stream().map(ValueCluster::from).toList());
	}

}
