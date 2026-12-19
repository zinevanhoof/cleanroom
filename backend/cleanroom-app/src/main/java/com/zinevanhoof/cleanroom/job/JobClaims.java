package com.zinevanhoof.cleanroom.job;

import java.util.Optional;
import java.util.UUID;

import com.zinevanhoof.cleanroom.action.ActionRepository;
import com.zinevanhoof.cleanroom.config.WorkerInstance;
import com.zinevanhoof.cleanroom.config.WorkerProperties;
import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.dataset.DatasetRepository;
import com.zinevanhoof.cleanroom.scan.ScanRepository;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The worker's job state changes, each in its own short transaction so none is held during DuckDB or LLM work. Every
 * write after the claim is conditional on the claim still being this worker's; when it is not, {@link JobLostException}.
 */
@Component
@RequiredArgsConstructor
public class JobClaims {

	private final JobRepository jobs;

	private final DatasetRepository datasets;

	private final ActionRepository actions;

	private final ScanRepository scans;

	private final WorkerInstance worker;

	private final WorkerProperties properties;

	/**
	 * A job this worker holds, with its dataset (loaded at the claim, detached).
	 *
	 * @param actionId the action an APPLY job applies
	 * @param scanId   the scan a SCAN job runs
	 */
	public record Claim(UUID jobId, JobType type, String worker, Dataset dataset, @Nullable UUID actionId,
			@Nullable UUID scanId) {

		public UUID requireActionId() {
			if (actionId == null)
				throw new IllegalStateException("Job " + jobId + " (" + type + ") has no action");
			return actionId;
		}

		public UUID requireScanId() {
			if (scanId == null)
				throw new IllegalStateException("Job " + jobId + " (" + type + ") has no scan");
			return scanId;
		}
	}

	/**
	 * Claims the oldest QUEUED job that may run now: the first of its dataset's queue, on a dataset with no RUNNING job,
	 * of an owner with fewer than {@code cleanroom.worker.max-running-per-user} RUNNING jobs.
	 */
	@Transactional
	public Optional<Claim> claimNext() {
		jobs.lockClaims();
		return jobs.lockNextQueued(properties.maxRunningPerUser()).flatMap(this::claimQueued);
	}

	/** @return the claim when this worker claimed the job, empty when it was not QUEUED */
	@Transactional
	public Optional<Claim> claim(UUID jobId) {
		return claimQueued(jobId);
	}

	private Optional<Claim> claimQueued(UUID jobId) {
		if (jobs.claim(jobId, worker.id()) == 0)
			return Optional.empty();
		Job job = jobs.findWithDataset(jobId).orElseThrow();
		UUID actionId = job.getAction() == null ? null : job.getAction().getId();
		UUID scanId = job.getScan() == null ? null : job.getScan().getId();
		return Optional.of(new Claim(jobId, job.getType(), worker.id(), job.getDataset(), actionId, scanId));
	}

	/** @return false when the claim is gone */
	@Transactional
	public boolean heartbeat(Claim claim) {
		return jobs.heartbeat(claim.jobId(), claim.worker()) == 1;
	}

	@Transactional
	public void progress(Claim claim, int progress, String message) {
		if (jobs.progress(claim.jobId(), claim.worker(), progress, message) == 0)
			throw new JobLostException(claim.jobId());
	}

	/**
	 * Marks the job DONE inside the caller's transaction, which writes the job's results after this call. When the
	 * claim is gone this throws first, so nothing of the result is written.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void done(Claim claim) {
		if (jobs.done(claim.jobId(), claim.worker()) == 0)
			throw new JobLostException(claim.jobId());
	}

	/**
	 * Fails the job. A failed PROFILE fails its dataset (there is nothing to show); a failed SCAN only fails its scan
	 * and a failed APPLY only its action (a SET_VALUE action goes back to being a draft, with the reason), so the
	 * dataset's current version stays usable.
	 *
	 * @return false when the claim was already gone, so nothing was changed
	 */
	@Transactional
	public boolean fail(Claim claim, String message) {
		if (jobs.failed(claim.jobId(), claim.worker(), message) == 0)
			return false;
		switch (claim.type()) {
			case PROFILE -> datasets.findById(claim.dataset().getId()).ifPresent(Dataset::failed);
			case SCAN -> scans.findById(claim.requireScanId()).ifPresent(scan -> scan.failed(message));
			case APPLY -> actions.findById(claim.requireActionId()).ifPresent(action -> action.failed(message));
		}
		return true;
	}

}
