package com.zinevanhoof.cleanroom.worker.profile;

import static com.zinevanhoof.cleanroom.worker.duckdb.Sql.identifier;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

import com.zinevanhoof.cleanroom.worker.config.StorageProperties;
import com.zinevanhoof.cleanroom.worker.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.worker.duckdb.DuckDbSessions;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Loads an uploaded file into a DuckLake table, which becomes the dataset's first version. Every column is stored
 * as text so all formats are profiled the same way; types are detected afterwards.
 */
@Component
@RequiredArgsConstructor
public class DatasetIngestor {

	private final StorageProperties storage;

	private final DuckDbSessions sessions;

	/** A dataset's table in the lake and the snapshot that created it. */
	public record LakeTable(String schema, String table, long snapshotId) {

		/** The table as stored on the dataset row, e.g. {@code main.ds_0f3c...}. */
		public String qualifiedName() {
			return schema + "." + table;
		}

		/** The table as DuckDB SQL refers to it through the attached lake. */
		public String sql() {
			return DuckDbSession.LAKE + "." + identifier(schema) + "." + identifier(table);
		}
	}

	public LakeTable ingest(DuckDbSession session, UUID datasetId, String objectKey, String fileFormat) throws SQLException {
		LakeTable target = new LakeTable("main", "ds_" + datasetId.toString().replace("-", ""), 0);
		String source = "s3://" + storage.uploadsBucket() + "/" + objectKey;
		if (fileFormat.equals("xlsx"))
			sessions.loadExcel(session);

		try (PreparedStatement create = session.connection().prepareStatement(
				// OR REPLACE: a retried job (its worker crashed after loading) finds the table already there.
				"CREATE OR REPLACE TABLE " + target.sql() + " AS SELECT COLUMNS(*)::VARCHAR FROM " + reader(fileFormat))) {
			create.setString(1, source);
			create.execute();
		}
		try (PreparedStatement snapshot = session.connection().prepareStatement("SELECT id FROM ducklake_current_snapshot(?)");) {
			snapshot.setString(1, DuckDbSession.LAKE);
			try (ResultSet result = snapshot.executeQuery()) {
				result.next();
				return new LakeTable(target.schema(), target.table(), result.getLong(1));
			}
		}
	}

	/** The DuckDB table function for a format, with the path as its one bind parameter. */
	private static String reader(String fileFormat) {
		return switch (fileFormat) {
			case "csv", "tsv", "txt" -> "read_csv(?, all_varchar = true)";
			case "parquet" -> "read_parquet(?)";
			case "json", "jsonl", "ndjson" -> "read_json(?)";
			case "xlsx" -> "read_xlsx(?, all_varchar = true)";
			default -> throw new IllegalArgumentException("Unsupported file format: " + fileFormat);
		};
	}

}
