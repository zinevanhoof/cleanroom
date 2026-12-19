package com.zinevanhoof.cleanroom.config;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Per-user limits on uploads.
 *
 * @param maxFileBytes      largest file a user may upload
 * @param maxQueuedJobs     how many queued or running jobs a user may have at once (how many run at once is
 *                          {@code cleanroom.worker.max-running-per-user})
 * @param allowedExtensions file extensions (lower case, no dot) the worker knows how to read with DuckDB
 */
@ConfigurationProperties("cleanroom.limits")
public record LimitsProperties(
		@DefaultValue("1GB") DataSize maxFileBytes,
		@DefaultValue("20") int maxQueuedJobs,
		@DefaultValue({ "csv", "tsv", "txt", "parquet", "json", "jsonl", "ndjson", "xlsx" }) List<String> allowedExtensions) {
}
