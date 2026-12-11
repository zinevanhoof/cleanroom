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
 * Starting, reading and discarding scans, the same way for every type; what a type looks for is its {@link ScanKind}.
 * Starting one takes the owner's job lock first (see {@link JobScheduler}).
 */
@Service
@RequiredArgsConstructor
@Transactional
public class ScanService {

	private final DatasetRepository datasets;

	private final ScanRepository scans;

	private final JobScheduler scheduler;

	/**
	 * Starts a scan of the current version and queues its SCAN job. The dataset's other scans under review are
	 * discarded.
	 *
	 * @param columns the positions of the columns to look at; every column when null or empty
	 */
	public ScanResponse start(UUID ownerId, UUID datasetId, ScanType type, @Nullable List<Integer> columns) {
		scheduler.lock(ownerId);
		Dataset dataset = owned(ownerId, datasetId);
		if (dataset.getStatus() != DatasetStatus.AWAITING_REVIEW || dataset.getCurrentVersion() == null)
			throw new ApiException(HttpStatus.CONFLICT, "dataset_not_ready", "This dataset is not ready yet");
		List<Integer> scope = columns == null || columns.isEmpty() ? null : scope(dataset.requireCurrentVersion(), columns);
		scans.findByDatasetIdAndStatus(datasetId, ScanStatus.SCANNED).forEach(Scan::discard);
		// Flushed so Hibernate has set createdAt for the response.
		Scan scan = scans.saveAndFlush(Scan.start(dataset, type, scope));
		scheduler.scan(dataset, scan);
		return ScanResponse.from(scan);
	}

	@Transactional(readOnly = true)
	public ScanResponse get(UUID ownerId, UUID datasetId, UUID scanId) {
		owned(ownerId, datasetId);
		return ScanResponse.from(scan(datasetId, scanId));
	}

	public void discard(UUID ownerId, UUID datasetId, UUID scanId) {
		owned(ownerId, datasetId);
		Scan scan = scan(datasetId, scanId);
		if (scan.getStatus() != ScanStatus.SCANNED)
			throw new ApiException(HttpStatus.CONFLICT, "scan_not_ready", "Only a finished scan can be discarded");
		scan.discard();
	}

	/** The chosen columns, checked against the current version and sorted. */
	private static List<Integer> scope(DatasetVersion current, List<Integer> columns) {
		Set<Integer> known = new HashSet<>(current.getColumns().stream().map(LakeColumn::position).toList());
		Set<Integer> seen = new HashSet<>();
		for (Integer position : columns)
			if (position == null || !known.contains(position) || !seen.add(position))
				throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request", "Unknown or repeated column position " + position);
		return columns.stream().sorted().toList();
	}

	private Dataset owned(UUID ownerId, UUID datasetId) {
		return datasets.findByIdAndOwnerId(datasetId, ownerId).orElseThrow(ApiException::notFound);
	}

	private Scan scan(UUID datasetId, UUID scanId) {
		return scans.findByIdAndDatasetId(scanId, datasetId).orElseThrow(ApiException::notFound);
	}

}
