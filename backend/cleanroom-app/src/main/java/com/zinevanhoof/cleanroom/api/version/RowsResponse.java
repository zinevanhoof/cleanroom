package com.zinevanhoof.cleanroom.api.version;

import java.util.List;

import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.version.DatasetVersion;

/**
 * A page of one version's rows ({@code GET /api/datasets/{id}/rows}).
 *
 * @param totalRows rows in the version
 * @param offset    the first row's index (0-based) in the version
 * @param rows      each row's values in column order, in their string form; NULL is null
 */
public record RowsResponse(int version, long totalRows, long offset, List<Column> columns, List<List<String>> rows) {

	public record Column(int position, String name, String dataType) {

		static Column from(LakeColumn column) {
			return new Column(column.position(), column.name(), column.type());
		}
	}

	public static RowsResponse from(DatasetVersion version, long offset, List<List<String>> rows) {
		return new RowsResponse(version.getNumber(), version.getSnapshot().rowCount(), offset,
				version.getColumns().stream().map(Column::from).toList(), rows);
	}

}
