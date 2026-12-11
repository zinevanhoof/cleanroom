package com.zinevanhoof.cleanroom.profile;

import static com.zinevanhoof.cleanroom.lake.Sql.identifier;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import com.zinevanhoof.cleanroom.storage.StorageProperties;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSessions;
import com.zinevanhoof.cleanroom.duckdb.LakeSnapshot;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Loads an uploaded file into a DuckLake table, which becomes the dataset's first version. Columns keep the file's own
 * types: Parquet, JSON and XLSX carry types, CSV does not, so CSV columns are text exactly as written (no guessing
 * that could drop leading zeros or misread dates). Types DuckLake cannot store (ENUM, UNION) become VARCHAR.
 */
@Component
@RequiredArgsConstructor
public class DatasetIngestor {

	/** The file is read into the job's local DuckDB first, so its types are known before the lake table is made. */
	private static final String STAGING = "upload";

	private final StorageProperties storage;

	private final DuckDbSessions sessions;

	/** @return the snapshot that made the table */
	public LakeSnapshot ingest(DuckDbSession session, LakeTable target, String objectKey, String fileFormat) throws SQLException {
		String source = "s3://" + storage.uploadsBucket() + "/" + objectKey;
		if (fileFormat.equals("xlsx"))
			sessions.loadExcel(session);

		try (PreparedStatement stage = session.connection().prepareStatement(
				"CREATE TABLE " + STAGING + " AS SELECT * FROM " + reader(fileFormat))) {
			stage.setString(1, source);
			stage.execute();
		}
		// OR REPLACE: a retried job (its worker crashed after loading) finds the table already there. On one thread, so
		// the rows get their rowids in the file's order (see DuckDbSession.singleThreaded).
		String load = "CREATE OR REPLACE TABLE " + target.sql() + " AS SELECT " + String.join(", ", selectList(session))
				+ " FROM " + STAGING;
		session.singleThreaded(() -> {
			session.execute(load);
			return null;
		});
		session.execute("DROP TABLE " + STAGING);
		return target.snapshot(session, LakeTable.currentSnapshot(session));
	}

	/** Every staged column, cast to VARCHAR when DuckLake cannot store its type. */
	private static List<String> selectList(DuckDbSession session) throws SQLException {
		List<String> columns = new ArrayList<>();
		try (PreparedStatement statement = session.connection().prepareStatement("DESCRIBE " + STAGING);
				ResultSet result = statement.executeQuery()) {
			while (result.next()) {
				String name = identifier(result.getString("column_name"));
				String type = result.getString("column_type");
				columns.add(type.startsWith("ENUM(") || type.startsWith("UNION(")
						? "CAST(%s AS VARCHAR) AS %s".formatted(name, name) : name);
			}
		}
		return columns;
	}

	/** The DuckDB table function for a format, with the path as its one bind parameter. */
	private static String reader(String fileFormat) {
		return switch (fileFormat) {
			case "csv", "tsv", "txt" -> "read_csv(?, all_varchar = true)";
			case "parquet" -> "read_parquet(?)";
			case "json", "jsonl", "ndjson" -> "read_json(?)";
			case "xlsx" -> "read_xlsx(?)";
			default -> throw new IllegalArgumentException("Unsupported file format: " + fileFormat);
		};
	}

}
