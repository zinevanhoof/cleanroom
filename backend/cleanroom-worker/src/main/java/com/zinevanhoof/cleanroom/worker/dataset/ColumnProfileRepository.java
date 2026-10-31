package com.zinevanhoof.cleanroom.worker.dataset;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ColumnProfileRepository extends JpaRepository<ColumnProfile, ColumnProfile.Key> {

	List<ColumnProfile> findByDatasetIdOrderByPosition(UUID datasetId);

}
