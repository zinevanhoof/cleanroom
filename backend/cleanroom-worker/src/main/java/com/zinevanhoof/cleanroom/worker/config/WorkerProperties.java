package com.zinevanhoof.cleanroom.worker.config;

import java.nio.file.Path;
import java.time.Duration;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param duckdb     resources for the per-job DuckDB database
 * @param clustering when and how values of a column are grouped into spelling variants
 * @param instanceId identifies this worker process in {@code job.claimed_by}; generated (host, pid, random) when unset
 * @param heartbeatInterval how often a running job's {@code heartbeat_at} is refreshed; must stay well below the
 *                   API's {@code cleanroom.jobs.reaper.stale-after}
 */
@ConfigurationProperties("cleanroom.worker")
public record WorkerProperties(
		@DefaultValue DuckDb duckdb,
		@DefaultValue Clustering clustering,
		@Nullable String instanceId,
		@DefaultValue("15s") Duration heartbeatInterval) {

	/**
	 * @param memoryLimit        DuckDB {@code memory_limit}
	 * @param threads            DuckDB {@code threads}
	 * @param tempRoot           where per-job database directories are created (deleted after the job); the JVM temp dir when unset
	 * @param extensionDirectory where DuckDB keeps downloaded extensions; DuckDB's default ({@code ~/.duckdb}) when unset
	 */
	public record DuckDb(
			@DefaultValue("1GB") String memoryLimit,
			@DefaultValue("2") int threads,
			@Nullable Path tempRoot,
			@Nullable Path extensionDirectory) {

		public Path tempRootOrDefault() {
			return tempRoot != null ? tempRoot : Path.of(System.getProperty("java.io.tmpdir"));
		}
	}

	/**
	 * @param maxDistinct         only columns with at most this many distinct values are clustered
	 * @param maxDistinctRatio    ...and whose distinct values are at most this share of their values (skips ids, emails)
	 * @param similarityThreshold minimum Jaro-Winkler similarity (0..1) between normalized values to group them
	 */
	public record Clustering(
			@DefaultValue("500") int maxDistinct,
			@DefaultValue("0.5") double maxDistinctRatio,
			@DefaultValue("0.9") double similarityThreshold) {
	}

}
