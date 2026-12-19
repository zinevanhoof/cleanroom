package com.zinevanhoof.cleanroom.version;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * A column profile's shapes, a page at a time: the API pages them, scans read the first ones. They are saved with
 * their profile ({@link ColumnProfile#getShapes}), never through here.
 */
public interface ColumnShapeRepository extends JpaRepository<ColumnShape, ColumnShape.Id> {

	/** A profile's shapes from rank {@code rank} on, most common first. */
	List<ColumnShape> findByIdProfileIdAndIdRankGreaterThanEqualOrderByIdRank(UUID profileId, int rank, Limit limit);

	/** How many shapes are stored for the profile. */
	int countByIdProfileId(UUID profileId);

	/** The shapes ranked {@code offset} to {@code offset + limit - 1}, most common first. */
	default List<ColumnShape> page(UUID profileId, int offset, int limit) {
		return findByIdProfileIdAndIdRankGreaterThanEqualOrderByIdRank(profileId, offset, Limit.of(limit));
	}

}
