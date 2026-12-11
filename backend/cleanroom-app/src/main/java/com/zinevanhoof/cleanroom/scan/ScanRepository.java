package com.zinevanhoof.cleanroom.scan;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ScanRepository extends JpaRepository<Scan, UUID> {

	Optional<Scan> findByIdAndDatasetId(UUID id, UUID datasetId);

	List<Scan> findByDatasetIdAndStatus(UUID datasetId, ScanStatus status);

	/** Newest first. */
	List<Scan> findByDatasetIdInAndStatusInOrderByCreatedAtDesc(Collection<UUID> datasetIds, Collection<ScanStatus> statuses);

}
