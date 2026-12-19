package com.zinevanhoof.cleanroom.action;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ActionRepository extends JpaRepository<Action, UUID> {

	Optional<Action> findByIdAndDatasetId(UUID id, UUID datasetId);

	/** Oldest first, the order of their tabs. */
	List<Action> findByDatasetIdInAndStatusInOrderByCreatedAt(Collection<UUID> datasetIds, Collection<ActionStatus> statuses);

}
