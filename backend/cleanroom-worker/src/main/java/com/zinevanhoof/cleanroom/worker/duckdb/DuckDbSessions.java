package com.zinevanhoof.cleanroom.worker.duckdb;

import static com.zinevanhoof.cleanroom.worker.duckdb.Sql.literal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;

import com.zinevanhoof.cleanroom.worker.config.StorageProperties;
import com.zinevanhoof.cleanroom.worker.config.WorkerProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.stereotype.Component;

/**
 * Opens per-job DuckDB sessions. The DuckLake catalog lives in the app's own Postgres (schema {@code ducklake},
 * created by a cleanroom-db migration) and its parquet data in the lake bucket.
 */
@Component
@RequiredArgsConstructor
public class DuckDbSessions {

	private static final String CATALOG_SCHEMA = "ducklake";

	private final WorkerProperties properties;

	private final StorageProperties storage;

	private final JdbcConnectionDetails postgres;

	public DuckDbSession open() throws SQLException {
		WorkerProperties.DuckDb config = properties.duckdb();
		Path directory = createDirectory(config.tempRootOrDefault());
		DuckDbSession session;
		try {
			session = DuckDbSession.open(directory);
		}
		catch (SQLException | RuntimeException e) {
			DuckDbSession.delete(directory);
			throw e;
		}
		try {
			session.execute("SET memory_limit = " + literal(config.memoryLimit()));
			session.execute("SET threads = " + config.threads());
			session.execute("SET temp_directory = " + literal(directory.resolve("tmp").toString()));
			if (config.extensionDirectory() != null)
				session.execute("SET extension_directory = " + literal(config.extensionDirectory().toString()));
			for (String extension : new String[] { "httpfs", "postgres", "ducklake" })
				session.execute("INSTALL " + extension + "; LOAD " + extension);
			session.execute("INSTALL rapidfuzz FROM community; LOAD rapidfuzz");

			// Default (unnamed) secrets, so read_csv('s3://...') and the ducklake:postgres attach pick them up.
			session.execute("CREATE SECRET (TYPE s3, KEY_ID %s, SECRET %s, REGION %s, ENDPOINT %s, URL_STYLE 'path', USE_SSL %s)"
				.formatted(literal(storage.accessKey()), literal(storage.secretKey()), literal(storage.region()),
						literal(storage.hostAndPort()), storage.useSsl()));
			URI database = URI.create(postgres.getJdbcUrl().substring("jdbc:".length()));
			session.execute("CREATE SECRET (TYPE postgres, HOST %s, PORT %d, DATABASE %s, USER %s, PASSWORD %s)"
				.formatted(literal(database.getHost()), database.getPort() < 0 ? 5432 : database.getPort(),
						literal(database.getPath().substring(1)), literal(postgres.getUsername()),
						literal(postgres.getPassword())));
			// Data inlining is off so every version is parquet in the lake bucket, however small.
			session.execute("ATTACH %s AS %s (DATA_PATH %s, METADATA_SCHEMA %s, DATA_INLINING_ROW_LIMIT 0)".formatted(
					literal("ducklake:postgres:dbname=" + database.getPath().substring(1)), DuckDbSession.LAKE,
					literal("s3://" + storage.lakeBucket() + "/"), literal(CATALOG_SCHEMA)));
			return session;
		}
		catch (SQLException | RuntimeException e) {
			session.close();
			throw e;
		}
	}

	/** Loads the excel extension, which only xlsx files need. */
	public void loadExcel(DuckDbSession session) throws SQLException {
		session.execute("INSTALL excel; LOAD excel");
	}

	private static Path createDirectory(Path root) {
		try {
			Files.createDirectories(root);
			return Files.createTempDirectory(root, "cleanroom-job-");
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

}
