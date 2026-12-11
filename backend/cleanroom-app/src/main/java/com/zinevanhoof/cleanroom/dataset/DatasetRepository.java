package com.zinevanhoof.cleanroom.dataset;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.EntityGraph.EntityGraphType;
import org.springframework.data.jpa.repository.JpaRepository;

/** The lookups by owner load the current version along (without its profiles), so a list is one query. */
public interface DatasetRepository extends JpaRepository<Dataset, UUID> {

	@EntityGraph(attributePaths = "currentVersion", type = EntityGraphType.LOAD)
	Optional<Dataset> findByIdAndOwnerId(UUID id, UUID ownerId);

	@EntityGraph(attributePaths = "currentVersion", type = EntityGraphType.LOAD)
	List<Dataset> findByOwnerIdOrderByCreatedAtDesc(UUID ownerId);

}
