package com.zinevanhoof.cleanroom.api.dataset;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.action.ActionStatus;
import com.zinevanhoof.cleanroom.action.ActionType;
import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.dataset.DatasetStatus;
import com.zinevanhoof.cleanroom.job.Job;
import com.zinevanhoof.cleanroom.job.JobStatus;
import com.zinevanhoof.cleanroom.job.JobType;
import com.zinevanhoof.cleanroom.scan.Scan;
import com.zinevanhoof.cleanroom.scan.ScanStatus;
import com.zinevanhoof.cleanroom.scan.ScanType;
import org.jspecify.annotations.Nullable;

/**
 * A dataset as the frontend shows it: the list, one dataset, and every {@code status} event of its stream. Its open
 * scans and drafts are the dataset page's tabs.
 *
 * @param phase          where the dataset is, derived from the dataset and its jobs
 * @param currentVersion the version the dataset is at; null until the upload is profiled
 * @param job            the job that runs now, else the next queued one, else the latest; null before the upload
 * @param jobs           the queued and running jobs, in the order they run
 * @param openScans      the scans whose tabs are open, oldest first
 * @param drafts         the actions whose tabs are open (drafts and those being applied), oldest first
 */
public record DatasetResponse(UUID id, String name, String fileFormat, long sizeBytes, DatasetStatus status, Phase phase,
		@Nullable Integer currentVersion, Instant createdAt, @Nullable JobState job, List<JobState> jobs,
		List<OpenScan> openScans, List<OpenDraft> drafts) {

	public enum Phase {
		UPLOADING, QUEUED, PROFILING,
		/** Viewable; no job queued or running. */
		READY,
		/** Viewable, with scans' or actions' jobs queued or running. */
		WORKING,
		FAILED;

		/** The status stream ends here; the frontend opens a new one when it queues the next scan or action. */
		public boolean finished() {
			return this == READY || this == FAILED;
		}
	}

	/**
	 * @param actionId the action an APPLY job applies
	 * @param scanId   the scan a SCAN job runs
	 */
	public record JobState(UUID id, JobType type, JobStatus status, int progress, @Nullable String message,
			@Nullable UUID actionId, @Nullable UUID scanId) {

		static JobState from(Job job) {
			return new JobState(job.getId(), job.getType(), job.getStatus(), job.getProgress(), job.getMessage(),
					job.getAction() == null ? null : job.getAction().getId(), job.getScan() == null ? null : job.getScan().getId());
		}
	}

	/**
	 * @param baseVersion the version it looked at; null while its job is queued
	 * @param scope       the positions of the columns it looks at; null for every column
	 */
	public record OpenScan(UUID id, ScanType type, ScanStatus status, @Nullable Integer baseVersion,
			@Nullable List<Integer> scope, Instant createdAt) {
	}

	public record OpenDraft(UUID id, ActionType type, ActionStatus status, Instant createdAt) {
	}

	/**
	 * @param jobs   the dataset's jobs, in creation order
	 * @param scans  its open scans, oldest first
	 * @param drafts its open drafts, oldest first
	 */
	public static DatasetResponse from(Dataset dataset, List<Job> jobs, List<Scan> scans, List<Action> drafts) {
		List<Job> active = jobs.stream().filter(job -> JobStatus.ACTIVE.contains(job.getStatus())).toList();
		Job shown = active.stream().filter(job -> job.getStatus() == JobStatus.RUNNING).findFirst()
			.or(() -> active.stream().findFirst())
			.orElse(jobs.isEmpty() ? null : jobs.getLast());
		return new DatasetResponse(dataset.getId(), dataset.getName(), dataset.getFileFormat(), dataset.getSizeBytes(),
				dataset.getStatus(), phase(dataset, shown, !active.isEmpty()),
				dataset.getCurrentVersion() == null ? null : dataset.getCurrentVersion().getNumber(), dataset.getCreatedAt(),
				shown == null ? null : JobState.from(shown), active.stream().map(JobState::from).toList(),
				scans.stream().map(scan -> new OpenScan(scan.getId(), scan.getType(), scan.getStatus(), scan.getBaseVersion(),
						scan.getScope(), scan.getCreatedAt())).toList(),
				drafts.stream().map(action -> new OpenDraft(action.getId(), action.getType(), action.getStatus(),
						action.getCreatedAt())).toList());
	}

	private static Phase phase(Dataset dataset, @Nullable Job shown, boolean working) {
		return switch (dataset.getStatus()) {
			case AWAITING_UPLOAD -> Phase.UPLOADING;
			case UPLOADED -> shown != null && shown.getStatus() == JobStatus.RUNNING ? Phase.PROFILING : Phase.QUEUED;
			case AWAITING_REVIEW -> working ? Phase.WORKING : Phase.READY;
			case FAILED -> Phase.FAILED;
		};
	}

}
