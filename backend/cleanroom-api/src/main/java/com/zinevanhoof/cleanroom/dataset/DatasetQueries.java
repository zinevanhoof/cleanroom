package com.zinevanhoof.cleanroom.dataset;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read side for the frontend. Every lookup is scoped to the owner; other users' datasets are "not found". */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DatasetQueries {

	private final DatasetRepository datasets;

	private final JobRepository jobs;

	private final ColumnProfileRepository profiles;

	public List<DatasetView> list(UUID ownerId) {
		List<Dataset> owned = datasets.findByOwnerIdOrderByCreatedAtDesc(ownerId);
		Map<UUID, Job> latestJobs = latestJobs(owned.stream().map(Dataset::getId).toList());
		return owned.stream().map(dataset -> DatasetView.of(dataset, latestJobs.get(dataset.getId()))).toList();
	}

	public DatasetView get(UUID ownerId, UUID datasetId) {
		Dataset dataset = owned(ownerId, datasetId);
		return DatasetView.of(dataset, latestJobs(List.of(datasetId)).get(datasetId));
	}

	public List<ColumnProfileView> profile(UUID ownerId, UUID datasetId) {
		owned(ownerId, datasetId);
		return profiles.findByDatasetIdOrderByPosition(datasetId).stream().map(ColumnProfileView::of).toList();
	}

	private Dataset owned(UUID ownerId, UUID datasetId) {
		return datasets.findByIdAndOwnerId(datasetId, ownerId).orElseThrow(ApiException::notFound);
	}

	private Map<UUID, Job> latestJobs(List<UUID> datasetIds) {
		if (datasetIds.isEmpty())
			return Map.of();
		// Ordered by creation, so the last job per dataset wins.
		return jobs.findByDatasetIds(datasetIds).stream()
			.collect(Collectors.toMap(job -> job.getDataset().getId(), Function.identity(), (older, newer) -> newer));
	}

}
