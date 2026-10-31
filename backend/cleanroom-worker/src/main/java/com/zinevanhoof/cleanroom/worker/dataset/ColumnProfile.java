package com.zinevanhoof.cleanroom.worker.dataset;

import java.io.Serializable;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One column of a dataset's profile. */
@Entity
@IdClass(ColumnProfile.Key.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class ColumnProfile {

	@Id
	private UUID datasetId;

	@Id
	private int position;

	private String name;

	private long rowCount;

	private long nullCount;

	/** Values that are blank after trimming (empty fields themselves are read as NULL). */
	private long emptyCount;

	private long distinctCount;

	@JdbcTypeCode(SqlTypes.JSON)
	private List<String> sampleValues;

	/** Non-blank values that cast to each type: integer, decimal, date, timestamp, boolean. */
	@JdbcTypeCode(SqlTypes.JSON)
	private Map<String, Long> castCounts;

	private String detectedType;

	@JdbcTypeCode(SqlTypes.JSON)
	private List<ValueCluster> valueClusters;

	public record Key(UUID datasetId, int position) implements Serializable {
	}

	/** Spellings of what is probably one value, e.g. Belgium / belgium / Belgie. */
	public record ValueCluster(String canonical, long totalCount, List<Variant> variants) {
	}

	/** @param similarity Jaro-Winkler similarity (0..1) of this variant's normalized form to the canonical one's */
	public record Variant(String value, long count, double similarity) {
	}

}
