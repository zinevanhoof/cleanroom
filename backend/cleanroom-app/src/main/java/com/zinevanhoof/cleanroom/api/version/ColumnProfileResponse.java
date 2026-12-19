package com.zinevanhoof.cleanroom.api.version;

import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import com.zinevanhoof.cleanroom.version.DatasetVersion;

/**
 * One column of one version's profile ({@code GET /api/datasets/{id}/profile} answers one per column). Its shapes come
 * a page at a time from {@code GET /api/datasets/{id}/shapes} ({@link ShapesResponse}).
 *
 * @param dataType      the column's type in the lake (the upload's own type; CSV columns are VARCHAR)
 * @param blankCount    VARCHAR only: values that are empty after trimming
 * @param shapeCount    distinct shapes in total
 */
public record ColumnProfileResponse(int version, int position, String name, String dataType, long rowCount, long nullCount,
		long blankCount, long distinctCount, long shapeCount) {

	/** @param version must have its profiles loaded */
	public static ColumnProfileResponse from(DatasetVersion version, LakeColumn column) {
		ColumnProfile profile = version.getProfiles().get(column.position());
		return new ColumnProfileResponse(version.getNumber(), column.position(), column.name(), column.type(),
				version.getSnapshot().rowCount(), profile.getNullCount(), profile.getBlankCount(),
				profile.getDistinctCount(), profile.getShapeCount());
	}

}
