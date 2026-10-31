package com.zinevanhoof.cleanroom.dataset;

import java.io.Serializable;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One column of a dataset's profile. Written by the worker; read-only here. */
@Entity
@Immutable
@IdClass(ColumnProfile.Key.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ColumnProfile {

	@Id
	private UUID datasetId;

	@Id
	private int position;

	private String name;

	private long rowCount;

	private long nullCount;

	private long emptyCount;

	private long distinctCount;

	@JdbcTypeCode(SqlTypes.JSON)
	private List<String> sampleValues;

	@JdbcTypeCode(SqlTypes.JSON)
	private Map<String, Long> castCounts;

	private String detectedType;

	@JdbcTypeCode(SqlTypes.JSON)
	private List<ValueCluster> valueClusters;

	public record Key(UUID datasetId, int position) implements Serializable {
	}

	public record ValueCluster(String canonical, long totalCount, List<Variant> variants) {
	}

	public record Variant(String value, long count, double similarity) {
	}

}
