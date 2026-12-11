package com.zinevanhoof.cleanroom.version;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.EntityGraph.EntityGraphType;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DatasetVersionRepository extends JpaRepository<DatasetVersion, UUID> {

	/** Newest first, each with the action that made it and the scan that action's selection came from. */
	@EntityGraph(attributePaths = { "action", "action.scan" }, type = EntityGraphType.LOAD)
	List<DatasetVersion> findByDatasetIdOrderByNumberDesc(UUID datasetId);

	Optional<DatasetVersion> findByDatasetIdAndNumber(UUID datasetId, int number);

	/** With the profiles loaded, so they can be used after the transaction. */
	@EntityGraph(attributePaths = "profiles", type = EntityGraphType.LOAD)
	Optional<DatasetVersion> findWithProfilesByDatasetIdAndNumber(UUID datasetId, int number);

	/** {@link #findWithProfilesByDatasetIdAndNumber} for a version that must exist. */
	default DatasetVersion getWithProfiles(UUID datasetId, int number) {
		return findWithProfilesByDatasetIdAndNumber(datasetId, number)
			.orElseThrow(() -> new IllegalStateException("Dataset " + datasetId + " has no version " + number));
	}

}
