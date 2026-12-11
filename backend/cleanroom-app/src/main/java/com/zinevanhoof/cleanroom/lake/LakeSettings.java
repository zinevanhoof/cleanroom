package com.zinevanhoof.cleanroom.lake;

import java.net.URI;
import java.nio.file.Path;

/**
 * Everything a DuckDB connection needs to reach the lake: Garage (S3) for the parquet data and Postgres for the
 * DuckLake catalog (schema {@value LakeConnections#CATALOG_SCHEMA}).
 *
 * @param s3Endpoint         e.g. {@code http://localhost:3900}; the scheme decides USE_SSL
 * @param lakeBucket         bucket with the parquet data of all versions
 * @param postgresJdbcUrl    the app's JDBC URL, e.g. {@code jdbc:postgresql://localhost:5432/mydatabase}
 * @param memoryLimit        DuckDB {@code memory_limit}, e.g. {@code 1GB}
 * @param tempDirectory      where DuckDB spills; DuckDB's default when null
 * @param extensionDirectory where DuckDB keeps downloaded extensions; DuckDB's default ({@code ~/.duckdb}) when null
 */
public record LakeSettings(
		URI s3Endpoint,
		String s3Region,
		String s3AccessKey,
		String s3SecretKey,
		String lakeBucket,
		String postgresJdbcUrl,
		String postgresUser,
		String postgresPassword,
		String memoryLimit,
		int threads,
		Path tempDirectory,
		Path extensionDirectory) {

	boolean useSsl() {
		return "https".equalsIgnoreCase(s3Endpoint.getScheme());
	}

	/** {@code host:port}, the form DuckDB's S3 secret expects. */
	String s3HostAndPort() {
		return s3Endpoint.getPort() < 0 ? s3Endpoint.getHost() : s3Endpoint.getHost() + ":" + s3Endpoint.getPort();
	}

	URI postgres() {
		return URI.create(postgresJdbcUrl.substring("jdbc:".length()));
	}

	String postgresDatabase() {
		return postgres().getPath().substring(1);
	}

}
