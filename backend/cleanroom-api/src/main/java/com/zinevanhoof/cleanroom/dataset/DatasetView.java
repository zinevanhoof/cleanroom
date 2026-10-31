package com.zinevanhoof.cleanroom.dataset;

import java.time.Instant;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * A dataset as the frontend shows it.
 *
 * @param phase where the dataset is in the upload → profile flow, derived from the dataset and its latest job
 * @param job   the latest job, if any
 */
public record DatasetView(UUID id, String name, String fileFormat, long sizeBytes, DatasetStatus status, Phase phase,
		Instant createdAt, @Nullable JobView job) {

	public enum Phase {
		UPLOADING, QUEUED, PROFILING, READY, FAILED;

		boolean finished() {
			return this == READY || this == FAILED;
		}
	}

	public record JobView(JobType type, JobStatus status, int progress, @Nullable String message) {
	}

	static DatasetView of(Dataset dataset, @Nullable Job job) {
		return new DatasetView(dataset.getId(), dataset.getName(), dataset.getFileFormat(), dataset.getSizeBytes(),
				dataset.getStatus(), phase(dataset, job), dataset.getCreatedAt(),
				job == null ? null : new JobView(job.getType(), job.getStatus(), job.getProgress(), job.getMessage()));
	}

	private static Phase phase(Dataset dataset, @Nullable Job job) {
		return switch (dataset.getStatus()) {
			case AWAITING_UPLOAD -> Phase.UPLOADING;
			case UPLOADED -> job != null && job.getStatus() == JobStatus.RUNNING ? Phase.PROFILING : Phase.QUEUED;
			case AWAITING_REVIEW -> Phase.READY;
			case FAILED -> Phase.FAILED;
		};
	}

}
