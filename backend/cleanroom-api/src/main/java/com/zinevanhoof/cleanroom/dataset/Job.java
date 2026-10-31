package com.zinevanhoof.cleanroom.dataset;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Work the worker does on a dataset. The API creates jobs and reaps ones whose worker stopped responding; the worker
 * moves them along while it holds the claim ({@code claimedBy}, kept alive through {@code heartbeatAt}).
 */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Job {

	@Id
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "dataset_id")
	private Dataset dataset;

	/** The dataset's owner, copied so per-user limits are a plain count. */
	private UUID ownerId;

	@Enumerated(EnumType.STRING)
	private JobType type;

	@Enumerated(EnumType.STRING)
	private JobStatus status;

	private int attempts;

	private int progress;

	private String message;

	private Instant createdAt;

	private Instant startedAt;

	private Instant finishedAt;

	/** The worker instance running the job, while RUNNING. */
	private String claimedBy;

	private Instant heartbeatAt;

	static Job queued(Dataset dataset, JobType type) {
		Job job = new Job();
		job.id = UUID.randomUUID();
		job.dataset = dataset;
		job.ownerId = dataset.getOwnerId();
		job.type = type;
		job.status = JobStatus.QUEUED;
		job.createdAt = Instant.now();
		return job;
	}

	/** Gives a job whose worker stopped responding back to the queue; the next claim counts as a new attempt. */
	void requeue() {
		status = JobStatus.QUEUED;
		claimedBy = null;
		heartbeatAt = null;
		progress = 0;
		message = "Requeued after the worker stopped responding";
	}

	void failStale() {
		status = JobStatus.FAILED;
		claimedBy = null;
		message = JobReaper.STALE_MESSAGE;
		finishedAt = Instant.now();
		dataset.failed();
	}

}
