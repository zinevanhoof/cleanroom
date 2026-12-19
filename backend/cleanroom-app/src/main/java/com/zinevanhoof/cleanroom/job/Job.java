package com.zinevanhoof.cleanroom.job;

import java.time.Instant;
import java.util.UUID;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.scan.Scan;
import jakarta.persistence.Column;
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
import org.hibernate.annotations.CreationTimestamp;

/**
 * Work on a dataset. {@link JobScheduler} queues it (the row is the queue entry), the worker claims it and moves it
 * along while it holds the claim ({@code claimedBy}, kept alive through {@code heartbeatAt}; its writes go through the
 * conditional updates in {@link JobRepository}), and {@link JobReaper} recovers it when the worker stops responding.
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

	/** The action an APPLY job applies; none for the other types. */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "action_id")
	private Action action;

	/** The scan a SCAN job runs; none for the other types. */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "scan_id")
	private Scan scan;

	@Enumerated(EnumType.STRING)
	private JobStatus status;

	private int attempts;

	private int progress;

	private String message;

	/** Set by Hibernate when the row is inserted. */
	@CreationTimestamp
	@Column(updatable = false)
	private Instant createdAt;

	private Instant startedAt;

	private Instant finishedAt;

	/** The worker instance running the job, while RUNNING. */
	private String claimedBy;

	private Instant heartbeatAt;

	static Job profile(Dataset dataset) {
		return queued(dataset, JobType.PROFILE, null, null);
	}

	static Job scan(Dataset dataset, Scan scan) {
		return queued(dataset, JobType.SCAN, null, scan);
	}

	static Job apply(Dataset dataset, Action action) {
		return queued(dataset, JobType.APPLY, action, null);
	}

	private static Job queued(Dataset dataset, JobType type, Action action, Scan scan) {
		Job job = new Job();
		job.id = UUID.randomUUID();
		job.dataset = dataset;
		job.action = action;
		job.scan = scan;
		job.ownerId = dataset.getOwnerId();
		job.type = type;
		job.status = JobStatus.QUEUED;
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

	/**
	 * Gives up on a job whose worker stopped responding. A PROFILE job fails its dataset (there is nothing to show); a
	 * SCAN job only fails its scan and an APPLY job only its action (a SET_VALUE action becomes a draft again), so the
	 * dataset's current version stays usable.
	 */
	void failStale() {
		status = JobStatus.FAILED;
		claimedBy = null;
		message = JobReaper.STALE_MESSAGE;
		finishedAt = Instant.now();
		switch (type) {
			case PROFILE -> dataset.failed();
			case SCAN -> scan.failed(JobReaper.STALE_MESSAGE);
			case APPLY -> action.failed(JobReaper.STALE_MESSAGE);
		}
	}

}
