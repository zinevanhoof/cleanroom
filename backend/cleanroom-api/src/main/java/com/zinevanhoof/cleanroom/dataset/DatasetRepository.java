package com.zinevanhoof.cleanroom.dataset;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface DatasetRepository extends JpaRepository<Dataset, UUID> {

	Optional<Dataset> findByIdAndOwnerId(UUID id, UUID ownerId);

	List<Dataset> findByOwnerIdOrderByCreatedAtDesc(UUID ownerId);

}
