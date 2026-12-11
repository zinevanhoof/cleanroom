package com.zinevanhoof.cleanroom.duckdb;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;

import com.zinevanhoof.cleanroom.lake.LakeConnections;
import com.zinevanhoof.cleanroom.lake.LakeSettings;
import com.zinevanhoof.cleanroom.config.WorkerProperties;
import com.zinevanhoof.cleanroom.storage.LakeProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.stereotype.Component;

/**
 * Opens per-job DuckDB sessions with the lake attached (writable, or read-only for scans), with the S3 settings of
 * {@code cleanroom.lake.*} and the resources of {@code cleanroom.worker.duckdb.*}. The DuckLake catalog lives in the
 * app's own Postgres (schema {@code ducklake}, created by the Flyway migration) and its parquet data in the lake bucket.
 */
@Component
@RequiredArgsConstructor
public class DuckDbSessions {

	/**
	 * A value's shape: lower-case and other non-upper-case letters as {@code a}, upper-case letters as {@code A},
	 * digits as {@code 9}, everything else kept. Same length as the value, e.g. {@code België 12} → {@code Aaaaaa 99}.
	 * Lower-case goes first so the {@code A}s written next are not turned into {@code a}s.
	 */
	static final String VALUE_SHAPE_MACRO = """
			CREATE MACRO value_shape(v) AS
			regexp_replace(regexp_replace(regexp_replace(v, '[\\p{Ll}\\p{Lt}\\p{Lm}\\p{Lo}]', 'a', 'g'), '\\p{Lu}', 'A', 'g'), '\\p{N}', '9', 'g')""";

	private final WorkerProperties properties;

	private final LakeProperties lake;

	private final JdbcConnectionDetails postgres;

	/** A session that may write the lake: for jobs that make versions (PROFILE, APPLY). */
	public DuckDbSession open() throws SQLException {
		return open(false);
	}

	/**
	 * A session whose lake is attached read-only, so any write to it fails: for scans, which only look. The session's
	 * own database (temp tables, macros) is still writable.
	 */
	public DuckDbSession openReadOnly() throws SQLException {
		return open(true);
	}

	private DuckDbSession open(boolean readOnly) throws SQLException {
		WorkerProperties.DuckDb config = properties.duckdb();
		Path directory = createDirectory(config.tempRootOrDefault());
		DuckDbSession session;
		try {
			session = DuckDbSession.open(directory, config.threads());
		}
		catch (SQLException | RuntimeException e) {
			DuckDbSession.delete(directory);
			throw e;
		}
		try {
			LakeConnections.configure(session.connection(), new LakeSettings(lake.s3Endpoint(), lake.s3Region(),
					lake.s3AccessKey(), lake.s3SecretKey(), lake.bucket(), postgres.getJdbcUrl(),
					postgres.getUsername(), postgres.getPassword(), config.memoryLimit(), config.threads(),
					directory.resolve("tmp"), config.extensionDirectory()), readOnly);
			session.execute("INSTALL rapidfuzz FROM community; LOAD rapidfuzz");
			session.execute(VALUE_SHAPE_MACRO);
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
