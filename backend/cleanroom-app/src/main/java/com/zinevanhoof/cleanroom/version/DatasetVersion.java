package com.zinevanhoof.cleanroom.version;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeSnapshot;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.OrderColumn;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.Mutability;
import org.hibernate.type.SqlTypes;
import org.hibernate.type.descriptor.java.Immutability;
import org.jspecify.annotations.Nullable;

/**
 * One version of a dataset: which data it has (a lake snapshot), what its columns are and what is in them. Made by
 * {@code Dataset.addVersion}, never updated.
 */
@Entity
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DatasetVersion {

	/** Set by Hibernate when the version is saved. */
	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	private UUID datasetId;

	/** 1 for the upload, then one higher for every applied action. */
	private int number;

	/** The action that made it; null for version 1. */
	@OneToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "action_id")
	private @Nullable Action action;

	@Embedded
	private LakeSnapshot snapshot;

	/** In column order: a column's position is its index. */
	@JdbcTypeCode(SqlTypes.JSON)
	@Mutability(Immutability.class)
	private List<LakeColumn> columns;

	/**
	 * One per column, in the same order (a profile's index is its column's position). Shared with the versions that
	 * kept a column; new ones are saved with the version. Only loaded when read, which must happen inside a transaction;
	 * code that uses them after it (the jobs) gets the version from {@link DatasetVersionRepository#getWithProfiles}.
	 */
	@ManyToMany(cascade = CascadeType.PERSIST)
	@JoinTable(name = "dataset_version_profile", joinColumns = @JoinColumn(name = "version_id"),
			inverseJoinColumns = @JoinColumn(name = "profile_id"))
	@OrderColumn(name = "position")
	private List<ColumnProfile> profiles;

	/** Set by Hibernate when the row is inserted. */
	@CreationTimestamp
	@Column(updatable = false)
	private Instant createdAt;

	/** For {@code Dataset.addVersion}, which picks the number. */
	public DatasetVersion(UUID datasetId, int number, @Nullable Action action, LakeSnapshot snapshot,
			List<LakeColumn> columns, List<ColumnProfile> profiles) {
		if (columns.size() != profiles.size())
			throw new IllegalArgumentException("%d columns with %d profiles".formatted(columns.size(), profiles.size()));
		for (int i = 0; i < columns.size(); i++)
			if (columns.get(i).position() != i)
				throw new IllegalArgumentException("Column %d has position %d".formatted(i, columns.get(i).position()));
		this.datasetId = datasetId;
		this.number = number;
		this.action = action;
		this.snapshot = snapshot;
		this.columns = List.copyOf(columns);
		this.profiles = new ArrayList<>(profiles);
	}

	/** The column at this position; throws when there is none. */
	public LakeColumn column(int position) {
		if (position < 0 || position >= columns.size())
			throw new IllegalArgumentException("Version %d has no column at position %d".formatted(number, position));
		return columns.get(position);
	}

}
