package com.zinevanhoof.cleanroom.dataset;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Recovery of jobs whose worker stopped responding (crashed, killed, lost its network).
 *
 * @param interval    how often the reaper runs ({@code @Scheduled} reads it as {@code cleanroom.jobs.reaper.interval})
 * @param staleAfter  a RUNNING job without a heartbeat for this long is considered abandoned; well above the
 *                    worker's heartbeat interval
 * @param maxAttempts claims a job may get; an abandoned job that used them all fails instead of being requeued
 * @param batchSize   jobs handled per run
 */
@ConfigurationProperties("cleanroom.jobs.reaper")
public record JobReaperProperties(
		@DefaultValue("60s") Duration interval,
		@DefaultValue("2m") Duration staleAfter,
		@DefaultValue("3") int maxAttempts,
		@DefaultValue("100") int batchSize) {
}
