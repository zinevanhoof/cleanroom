package com.zinevanhoof.cleanroom.api.dataset;

import java.time.Instant;
import java.util.UUID;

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
 * A dataset as the frontend shows it: the list, one dataset, and every {@code status} event of its stream.
 *
 * @param phase          where the dataset is, derived from the dataset and its latest job
 * @param currentVersion the version the dataset is at; null until the upload is profiled
 * @param job            the latest job, if any
 * @param openScan       the latest scan that is still running or under review, if any
 */
public record DatasetResponse(UUID id, String name, String fileFormat, long sizeBytes, DatasetStatus status, Phase phase,
		@Nullable Integer currentVersion, Instant createdAt, @Nullable LatestJob job, @Nullable OpenScan openScan) {

	public enum Phase {
		UPLOADING, QUEUED, PROFILING,
		/** Viewable; no job running. */
		READY,
		/** Viewable, with a scan's or an action's job queued or running. */
		WORKING,
		FAILED;

		/** The status stream ends here; the frontend opens a new one when it starts the next scan or action. */
		public boolean finished() {
			return this == READY || this == FAILED;
		}
	}

	/**
	 * @param actionId the action an APPLY job applies
	 * @param scanId   the scan a SCAN job runs
	 */
	public record LatestJob(JobType type, JobStatus status, int progress, @Nullable String message,
			@Nullable UUID actionId, @Nullable UUID scanId) {
	}

	public record OpenScan(UUID id, ScanType type, ScanStatus status) {
	}

	public static DatasetResponse from(Dataset dataset, @Nullable Job job, @Nullable Scan openScan) {
		return new DatasetResponse(dataset.getId(), dataset.getName(), dataset.getFileFormat(), dataset.getSizeBytes(),
				dataset.getStatus(), phase(dataset, job),
				dataset.getCurrentVersion() == null ? null : dataset.getCurrentVersion().getNumber(), dataset.getCreatedAt(),
				job == null ? null : new LatestJob(job.getType(), job.getStatus(), job.getProgress(), job.getMessage(),
						job.getAction() == null ? null : job.getAction().getId(), job.getScan() == null ? null : job.getScan().getId()),
				openScan == null ? null : new OpenScan(openScan.getId(), openScan.getType(), openScan.getStatus()));
	}

	private static Phase phase(Dataset dataset, @Nullable Job job) {
		return switch (dataset.getStatus()) {
			case AWAITING_UPLOAD -> Phase.UPLOADING;
			case UPLOADED -> job != null && job.getStatus() == JobStatus.RUNNING ? Phase.PROFILING : Phase.QUEUED;
			case AWAITING_REVIEW -> job != null && JobStatus.ACTIVE.contains(job.getStatus()) ? Phase.WORKING : Phase.READY;
			case FAILED -> Phase.FAILED;
		};
	}

}
