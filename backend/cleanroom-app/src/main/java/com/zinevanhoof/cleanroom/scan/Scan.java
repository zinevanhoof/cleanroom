package com.zinevanhoof.cleanroom.scan;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.zinevanhoof.cleanroom.dataset.Dataset;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * A look at one version of a dataset ({@code baseVersion}): its SCAN job reads the data and stores what it found
 * ({@link ScanResult}). It never changes the data; an action can use what it found. What it looks for depends on its
 * type ({@link ScanKind}).
 */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Scan {

	@Id
	private UUID id;

	private UUID datasetId;

	@Enumerated(EnumType.STRING)
	private ScanType type;

	@Enumerated(EnumType.STRING)
	private ScanStatus status;

	private int baseVersion;

	/** The positions of the columns it looks at; null for every column. */
	@JdbcTypeCode(SqlTypes.JSON)
	private @Nullable List<Integer> scope;

	/** What the SCAN job found, once SCANNED. */
	@JdbcTypeCode(SqlTypes.JSON)
	private @Nullable ScanResult result;

	private @Nullable String message;

	/** Set by Hibernate when the row is inserted (at flush, so null on a scan that is not yet saved). */
	@CreationTimestamp
	@Column(updatable = false)
	private Instant createdAt;

	/** Set by Hibernate on insert and on every update that changes a column. */
	@UpdateTimestamp
	private Instant updatedAt;

	/**
	 * A new scan of the dataset's current version, about to be queued.
	 *
	 * @param scope the positions of the columns to look at; null for every column
	 */
	static Scan start(Dataset dataset, ScanType type, @Nullable List<Integer> scope) {
		Scan scan = new Scan();
		scan.id = UUID.randomUUID();
		scan.datasetId = dataset.getId();
		scan.type = type;
		scan.status = ScanStatus.SCANNING;
		scan.baseVersion = dataset.requireCurrentVersion().getNumber();
		scan.scope = scope;
		return scan;
	}

	/** Whether it looked at the column at this position. */
	public boolean covers(int position) {
		return scope == null || scope.contains(position);
	}

	void scanned(ScanResult result) {
		this.result = result;
		this.status = ScanStatus.SCANNED;
	}

	void discard() {
		this.status = ScanStatus.DISCARDED;
	}

	/** Its job failed (or its worker stopped responding); nothing else is affected. */
	public void failed(String message) {
		this.status = ScanStatus.FAILED;
		this.message = message;
	}

}
