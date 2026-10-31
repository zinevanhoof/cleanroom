package com.zinevanhoof.cleanroom.worker.dataset;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * The worker's view of a job. Status values match the API's {@code JobStatus}. All writes go through the conditional
 * updates in {@link JobRepository}, never through this entity, so a worker that lost its claim cannot overwrite them.
 */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Job {

	@Id
	private UUID id;

	private UUID datasetId;

	private String status;

	private int attempts;

	private int progress;

	private String message;

	private Instant startedAt;

	private Instant finishedAt;

	private String claimedBy;

	private Instant heartbeatAt;

}
