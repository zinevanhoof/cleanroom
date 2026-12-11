package com.zinevanhoof.cleanroom.action;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ActionRepository extends JpaRepository<Action, UUID> {

	Optional<Action> findByIdAndDatasetId(UUID id, UUID datasetId);

}
