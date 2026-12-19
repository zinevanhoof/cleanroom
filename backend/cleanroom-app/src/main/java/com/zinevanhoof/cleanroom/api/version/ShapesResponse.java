package com.zinevanhoof.cleanroom.api.version;

import java.util.List;

import com.zinevanhoof.cleanroom.version.ColumnShape;

/**
 * A page of one column's value shapes, most common first ({@code GET /api/datasets/{id}/shapes}).
 *
 * @param offset     the first shape's rank (0 = the most common)
 * @param stored     how many of the column's shapes are stored: all of them, or the most common
 *                   {@code cleanroom.worker.shapes.max-shapes}; pages end there
 * @param shapeCount distinct shapes in the column
 */
public record ShapesResponse(int version, int position, int offset, int stored, long shapeCount, List<Shape> shapes) {

	/**
	 * Values that look alike: upper-case letters as A, other letters as a, digits as 9, everything else kept.
	 *
	 * @param shape          e.g. {@code 9999-99-99}
	 * @param count          values with this shape
	 * @param distinctValues distinct values with this shape
	 * @param examples       its most common values
	 */
	public record Shape(String shape, long count, long distinctValues, List<String> examples) {

		static Shape from(ColumnShape shape) {
			return new Shape(shape.getShape(), shape.getCount(), shape.getDistinctValues(), shape.getExamples());
		}
	}

	public static ShapesResponse from(int version, int position, int offset, int stored, long shapeCount,
			List<ColumnShape> shapes) {
		return new ShapesResponse(version, position, offset, stored, shapeCount, shapes.stream().map(Shape::from).toList());
	}

}
