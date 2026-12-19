package com.zinevanhoof.cleanroom.version;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/**
 * What is in one column of a version: statistics about its values. What the column is (its name and type) is the
 * {@code LakeColumn} at the same position in the version. Made when the column is profiled and saved, with its shapes,
 * by the version that gets it; never updated. A version whose action did not change the column (or a restore) keeps
 * the same profile, so versions share it and its shapes.
 */
@Entity
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ColumnProfile {

	@Id
	private UUID id;

	private UUID datasetId;

	private long nullCount;

	/** VARCHAR only: non-null values that are empty after trimming. */
	private long blankCount;

	private long distinctCount;

	/** Distinct shapes in total (more than are stored when the column has many). */
	private long shapeCount;

	/**
	 * The most common shapes, rank 0 first; saved with the profile. Read them a page at a time with
	 * {@link ColumnShapeRepository}: there can be a thousand.
	 */
	@OneToMany(cascade = CascadeType.PERSIST)
	@JoinColumn(name = "profile_id", insertable = false, updatable = false)
	@OrderBy("id.rank")
	private List<ColumnShape> shapes;

	/** @param shapes its most common shapes, made with this {@code id}, ranked 0, 1, 2, ... */
	public ColumnProfile(UUID id, UUID datasetId, long nullCount, long blankCount, long distinctCount, long shapeCount,
			List<ColumnShape> shapes) {
		for (int i = 0; i < shapes.size(); i++)
			if (!shapes.get(i).getId().profileId().equals(id) || shapes.get(i).getId().rank() != i)
				throw new IllegalArgumentException("Shape %d of profile %s is %s".formatted(i, id, shapes.get(i).getId()));
		this.id = id;
		this.datasetId = datasetId;
		this.nullCount = nullCount;
		this.blankCount = blankCount;
		this.distinctCount = distinctCount;
		this.shapeCount = shapeCount;
		this.shapes = new ArrayList<>(shapes);
	}

}
