package com.zinevanhoof.cleanroom.storage;

import java.net.URI;
import java.nio.file.Path;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How the app reaches the lake: read-only to page through a version's rows ({@link LakeReader}), and writable in the
 * jobs' DuckDB sessions ({@code duckdb/DuckDbSessions}, which take memory and threads from
 * {@code cleanroom.worker.duckdb.*} instead). The S3 settings default to the
 * {@code spring.cloud.aws.*} ones in application.properties; the catalog is the app's own Postgres.
 *
 * @param memoryLimit        DuckDB {@code memory_limit} for the rows endpoint's one DuckDB
 * @param threads            DuckDB {@code threads}
 * @param extensionDirectory where DuckDB keeps downloaded extensions; DuckDB's default ({@code ~/.duckdb}) when unset
 */
@ConfigurationProperties("cleanroom.lake")
public record LakeProperties(
		URI s3Endpoint,
		String s3Region,
		String s3AccessKey,
		String s3SecretKey,
		@DefaultValue("lake") String bucket,
		@DefaultValue("512MB") String memoryLimit,
		@DefaultValue("2") int threads,
		@Nullable Path extensionDirectory) {
}
