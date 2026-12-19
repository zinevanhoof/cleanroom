package com.zinevanhoof.cleanroom.version;

import java.util.List;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Values of one column that look alike: upper-case letters as A, other letters as a, digits as 9, everything else
 * kept. One of a {@link ColumnProfile}'s most common shapes, saved with it and never updated; versions that share the
 * profile share its shapes.
 */
@Entity
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ColumnShape {

	/**
	 * @param rank 0 for the most common shape (most values, then by shape), then 1, 2, ... without gaps
	 */
	@Embeddable
	public record Id(@Column(name = "profile_id") UUID profileId, int rank) {
	}

	@EmbeddedId
	private Id id;

	/** E.g. {@code 9999-99-99}. */
	private String shape;

	/** Values with this shape. */
	@Column(name = "value_count")
	private long count;

	/** Distinct values with this shape. */
	private long distinctValues;

	/** Its most common values, most common first. */
	@JdbcTypeCode(SqlTypes.ARRAY)
	private List<String> examples;

	public ColumnShape(UUID profileId, int rank, String shape, long count, long distinctValues, List<String> examples) {
		this.id = new Id(profileId, rank);
		this.shape = shape;
		this.count = count;
		this.distinctValues = distinctValues;
		this.examples = List.copyOf(examples);
	}

}
