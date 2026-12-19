package com.zinevanhoof.cleanroom.scan;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.zinevanhoof.cleanroom.api.scan.ScanResponse;
import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.dataset.DatasetRepository;
import com.zinevanhoof.cleanroom.dataset.DatasetStatus;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.job.JobScheduler;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Drafting, starting, reading and discarding scans, the same way for every type; what a type looks for is its
 * {@link ScanKind}. Whatever queues or removes a job takes the owner's job lock first (see {@link JobScheduler}).
 */
@Service
@RequiredArgsConstructor
@Transactional
public class ScanService {

	private final DatasetRepository datasets;

	private final ScanRepository scans;

	private final JobScheduler scheduler;

	/**
	 * Makes a draft scan, for the user to choose its columns in its tab; nothing is queued until it is started. The
	 * dataset's other scans stay open.
	 *
	 * @param columns the positions of the columns to look at; every column when null or empty
	 */
	public ScanResponse draft(UUID ownerId, UUID datasetId, ScanType type, @Nullable List<Integer> columns) {
		Dataset dataset = ready(ownerId, datasetId);
		// Flushed so Hibernate has set createdAt for the response.
		return ScanResponse.from(scans.saveAndFlush(Scan.draft(dataset, type, scope(dataset.requireCurrentVersion(), columns))));
	}

	/**
	 * Replaces a draft's columns (409 {@code not_a_draft} once it was started).
	 *
	 * @param columns the positions of the columns to look at; every column when null or empty
	 */
	public ScanResponse update(UUID ownerId, UUID datasetId, UUID scanId, @Nullable List<Integer> columns) {
		Dataset dataset = ready(ownerId, datasetId);
		Scan scan = draft(datasetId, scanId);
		scan.rescope(scope(dataset.requireCurrentVersion(), columns));
		return ScanResponse.from(scans.saveAndFlush(scan));
	}

	/**
	 * Starts a draft: its columns are checked again on the current version (a restore may have changed them since)
	 * and its SCAN job is queued after the dataset's other jobs. It looks at the version that is current when the job
	 * starts.
	 */
	public ScanResponse start(UUID ownerId, UUID datasetId, UUID scanId) {
		scheduler.lock(ownerId);
		Dataset dataset = ready(ownerId, datasetId);
		Scan scan = draft(datasetId, scanId);
		scope(dataset.requireCurrentVersion(), scan.getScope());
		scan.start();
		scheduler.scan(dataset, scan);
		return ScanResponse.from(scan);
	}

	@Transactional(readOnly = true)
	public ScanResponse get(UUID ownerId, UUID datasetId, UUID scanId) {
		owned(ownerId, datasetId);
		return ScanResponse.from(scan(datasetId, scanId));
	}

	/**
	 * Closes a scan in any state. A draft is deleted (the close toast's Undo makes a new one). A started scan's queued
	 * or running job is removed; a running worker discards its work when it finds its claim gone.
	 */
	public void discard(UUID ownerId, UUID datasetId, UUID scanId) {
		scheduler.lock(ownerId);
		owned(ownerId, datasetId);
		Scan scan = scan(datasetId, scanId);
		if (scan.getStatus() == ScanStatus.DISCARDED)
			return;
		if (scan.isDraft()) {
			scans.delete(scan);
			return;
		}
		scheduler.cancelScan(scanId);
		scan.discard();
	}

	/**
	 * Undoes closing a scan: a finished one comes back as it was; one that was closed while queued or running is
	 * queued again, at the back of the queue. A scan that is open is answered as it is.
	 */
	public ScanResponse reopen(UUID ownerId, UUID datasetId, UUID scanId) {
		scheduler.lock(ownerId);
		Dataset dataset = owned(ownerId, datasetId);
		Scan scan = scan(datasetId, scanId);
		if (scan.reopen())
			scheduler.scan(requireReady(dataset), scan);
		return ScanResponse.from(scan);
	}

	/** The chosen columns, checked against the current version and sorted; null (every column) when none. */
	private static @Nullable List<Integer> scope(DatasetVersion current, @Nullable List<Integer> columns) {
		if (columns == null || columns.isEmpty())
			return null;
		Set<Integer> known = new HashSet<>(current.getColumns().stream().map(LakeColumn::position).toList());
		Set<Integer> seen = new HashSet<>();
		for (Integer position : columns) {
			if (position == null || !known.contains(position))
				throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request",
						"Column " + position + " is not in the current version; choose the columns again");
			if (!seen.add(position))
				throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request", "Column " + position + " is chosen twice");
		}
		return columns.stream().sorted().toList();
	}

	private Dataset owned(UUID ownerId, UUID datasetId) {
		return datasets.findByIdAndOwnerId(datasetId, ownerId).orElseThrow(ApiException::notFound);
	}

	private Dataset ready(UUID ownerId, UUID datasetId) {
		return requireReady(owned(ownerId, datasetId));
	}

	private static Dataset requireReady(Dataset dataset) {
		if (dataset.getStatus() != DatasetStatus.AWAITING_REVIEW || dataset.getCurrentVersion() == null)
			throw new ApiException(HttpStatus.CONFLICT, "dataset_not_ready", "This dataset is not ready yet");
		return dataset;
	}

	private Scan draft(UUID datasetId, UUID scanId) {
		Scan scan = scan(datasetId, scanId);
		if (!scan.isDraft())
			throw new ApiException(HttpStatus.CONFLICT, "not_a_draft",
					"This scan is %s, so it can no longer be changed".formatted(scan.getStatus().name().toLowerCase()));
		return scan;
	}

	private Scan scan(UUID datasetId, UUID scanId) {
		return scans.findByIdAndDatasetId(scanId, datasetId).orElseThrow(ApiException::notFound);
	}

}
