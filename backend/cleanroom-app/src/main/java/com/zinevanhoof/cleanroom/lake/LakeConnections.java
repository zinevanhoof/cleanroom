package com.zinevanhoof.cleanroom.lake;

import static com.zinevanhoof.cleanroom.lake.Sql.literal;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Sets up a DuckDB connection for the lake: resources, the httpfs/postgres/ducklake extensions, default S3 and
 * Postgres secrets, and the DuckLake attached as {@value #LAKE}. Data inlining is off, so every version is parquet in
 * the lake bucket, however small.
 */
public final class LakeConnections {

	/** The name the DuckLake is attached under; tables are {@code lake.main.ds_<id>}. */
	public static final String LAKE = "lake";

	/** Postgres schema that holds the DuckLake catalog (created by a Flyway migration, V4). */
	public static final String CATALOG_SCHEMA = "ducklake";

	private LakeConnections() {
	}

	/**
	 * @param readOnly attach the lake read-only (the API only reads; the worker writes versions)
	 */
	public static void configure(Connection connection, LakeSettings settings, boolean readOnly) throws SQLException {
		execute(connection, "SET memory_limit = " + literal(settings.memoryLimit()));
		execute(connection, "SET threads = " + settings.threads());
		if (settings.tempDirectory() != null)
			execute(connection, "SET temp_directory = " + literal(settings.tempDirectory().toString()));
		if (settings.extensionDirectory() != null)
			execute(connection, "SET extension_directory = " + literal(settings.extensionDirectory().toString()));
		for (String extension : new String[] { "httpfs", "postgres", "ducklake" })
			execute(connection, "INSTALL " + extension + "; LOAD " + extension);

		// Default (unnamed) secrets, so read_csv('s3://...') and the ducklake:postgres attach pick them up.
		execute(connection, "CREATE SECRET (TYPE s3, KEY_ID %s, SECRET %s, REGION %s, ENDPOINT %s, URL_STYLE 'path', USE_SSL %s)"
			.formatted(literal(settings.s3AccessKey()), literal(settings.s3SecretKey()), literal(settings.s3Region()),
					literal(settings.s3HostAndPort()), settings.useSsl()));
		var postgres = settings.postgres();
		execute(connection, "CREATE SECRET (TYPE postgres, HOST %s, PORT %d, DATABASE %s, USER %s, PASSWORD %s)"
			.formatted(literal(postgres.getHost()), postgres.getPort() < 0 ? 5432 : postgres.getPort(),
					literal(settings.postgresDatabase()), literal(settings.postgresUser()),
					literal(settings.postgresPassword())));
		execute(connection, "ATTACH %s AS %s (DATA_PATH %s, METADATA_SCHEMA %s, DATA_INLINING_ROW_LIMIT 0%s)".formatted(
				literal("ducklake:postgres:dbname=" + settings.postgresDatabase()), LAKE,
				literal("s3://" + settings.lakeBucket() + "/"), literal(CATALOG_SCHEMA), readOnly ? ", READ_ONLY" : ""));
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

}
