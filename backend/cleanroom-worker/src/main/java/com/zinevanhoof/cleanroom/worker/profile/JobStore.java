package com.zinevanhoof.cleanroom.worker.profile;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.zinevanhoof.cleanroom.worker.config.WorkerInstance;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfile;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfileRepository;
import com.zinevanhoof.cleanroom.worker.dataset.Dataset;
import com.zinevanhoof.cleanroom.worker.dataset.DatasetRepository;
import com.zinevanhoof.cleanroom.worker.dataset.JobRepository;
import com.zinevanhoof.cleanroom.worker.profile.DatasetIngestor.LakeTable;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Job and dataset state changes, each in its own short transaction so none is held during DuckDB work. Every write
 * after the claim is conditional on the claim still being this worker's; when it is not, {@link JobLostException}.
 */
@Component
@RequiredArgsConstructor
class JobStore {

	private final JobRepository jobs;

	private final DatasetRepository datasets;

	private final ColumnProfileRepository profiles;

	private final WorkerInstance worker;

	/** A job this worker holds, with its dataset. */
	record Claim(UUID jobId, String worker, Dataset dataset) {
	}

	/** @return the claim when this worker claimed the job, empty when it was not QUEUED */
	@Transactional
	public Optional<Claim> claim(UUID jobId) {
		if (jobs.claim(jobId, worker.id()) == 0)
			return Optional.empty();
		UUID datasetId = jobs.findById(jobId).orElseThrow().getDatasetId();
		return Optional.of(new Claim(jobId, worker.id(), datasets.findById(datasetId).orElseThrow()));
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

	/** Stores the profile and finishes the job. Nothing is written when the claim is gone (the job update comes first). */
	@Transactional
	public void complete(Claim claim, LakeTable table, List<ColumnProfile> columns) {
		if (jobs.done(claim.jobId(), claim.worker()) == 0)
			throw new JobLostException(claim.jobId());
		profiles.saveAll(columns);
		datasets.findById(claim.dataset().getId()).orElseThrow().profiled(table.qualifiedName(), table.snapshotId());
	}

	/** @return false when the claim was already gone, so neither the job nor the dataset was changed */
	@Transactional
	public boolean fail(Claim claim, String message) {
		if (jobs.failed(claim.jobId(), claim.worker(), message) == 0)
			return false;
		datasets.findById(claim.dataset().getId()).ifPresent(Dataset::failed);
		return true;
	}

}
