package com.zinevanhoof.cleanroom.job;

import java.util.UUID;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.config.LimitsProperties;
import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.scan.Scan;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates jobs within the active-job limits, which the database enforces: one QUEUED/RUNNING job per dataset (a
 * partial unique index) and {@code cleanroom.limits.max-active-jobs} per user (counted under a per-owner advisory
 * lock). Either conflict is a 409 {@code too_many_active_jobs}. A queued job is just its QUEUED row: the worker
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
	 * a job for this owner takes it before counting their active jobs, so count-then-insert cannot interleave.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void lock(UUID ownerId) {
		jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(?))").param(ownerId.toString()).query((row, i) -> 1).list();
	}

	/** Fails fast when the owner is at the limit (checked again, under the lock, by {@link #schedule}). */
	public void checkActiveJobs(UUID ownerId) {
		if (jobs.countByOwnerIdAndStatusIn(ownerId, JobStatus.ACTIVE) >= limits.maxActiveJobs())
			throw activeJobConflict();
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
		checkActiveJobs(queued.getOwnerId());
		Job job;
		try {
			// Flush now so the one-active-job-per-dataset index is checked here, not at commit.
			job = jobs.saveAndFlush(queued);
		}
		catch (DataIntegrityViolationException e) {
			throw activeJobConflict();
		}
		events.publishEvent(new JobQueued(job.getId()));
		return job;
	}

	private ApiException activeJobConflict() {
		String message = limits.maxActiveJobs() == 1 ? "You already have a job running"
				: "You already have %d jobs running".formatted(limits.maxActiveJobs());
		return new ApiException(HttpStatus.CONFLICT, "too_many_active_jobs", message);
	}

}
