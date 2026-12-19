package com.zinevanhoof.cleanroom.job;

import java.util.UUID;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.config.LimitsProperties;
import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.scan.Scan;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Queues jobs. A user may have {@code cleanroom.limits.max-queued-jobs} queued or running jobs (counted under a
 * per-owner advisory lock, else a 409 {@code too_many_queued_jobs}); a dataset may have any number, which run one at a
 * time in the order they were queued ({@link JobClaims#claimNext}). A queued job is just its QUEUED row: the worker
 * ({@link JobPoller}) claims it from the table once the transaction commits.
 */
@Component
@RequiredArgsConstructor
public class JobScheduler {

	private final JobRepository jobs;

	private final ApplicationEventPublisher events;

	private final LimitsProperties limits;

	private final JdbcClient jdbc;

	/**
	 * Takes a transaction-scoped advisory lock on the owner, released at commit or rollback. Everything that creates
	 * a job for this owner takes it before counting their queued jobs, so count-then-insert cannot interleave.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void lock(UUID ownerId) {
		jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(?))").param(ownerId.toString()).query((row, i) -> 1).list();
	}

	/** Fails fast when the owner is at the limit (checked again, under the lock, by {@link #schedule}). */
	public void checkQueuedJobs(UUID ownerId) {
		if (jobs.countByOwnerIdAndStatusIn(ownerId, JobStatus.ACTIVE) >= limits.maxQueuedJobs())
			throw new ApiException(HttpStatus.CONFLICT, "too_many_queued_jobs",
					"You already have %d jobs queued or running; wait for some to finish".formatted(limits.maxQueuedJobs()));
	}

	/** Queues the PROFILE job of an uploaded dataset; call {@link #lock} first in the same transaction. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Job profile(Dataset dataset) {
		return schedule(Job.profile(dataset));
	}

	/** Queues a scan's SCAN job; call {@link #lock} first in the same transaction. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Job scan(Dataset dataset, Scan scan) {
		return schedule(Job.scan(dataset, scan));
	}

	/** Queues an action's APPLY job; call {@link #lock} first in the same transaction. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Job apply(Dataset dataset, Action action) {
		return schedule(Job.apply(dataset, action));
	}

	private Job schedule(Job queued) {
		checkQueuedJobs(queued.getOwnerId());
		// Flushed so createdAt (the queue order) is set.
		Job job = jobs.saveAndFlush(queued);
		events.publishEvent(new JobQueued(job.getId()));
		return job;
	}

	/** Stops a scan's job, queued or running (a running scan only reads, so stopping it leaves nothing behind). */
	@Transactional(propagation = Propagation.MANDATORY)
	public void cancelScan(UUID scanId) {
		jobs.deleteActiveScanJob(scanId);
	}

	/**
	 * Takes an action's APPLY job out of the queue; false when it already started. A running apply cannot be stopped:
	 * it may already have written to the lake.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean cancelQueuedApply(UUID actionId) {
		return jobs.deleteQueuedApplyJob(actionId) > 0;
	}

}
