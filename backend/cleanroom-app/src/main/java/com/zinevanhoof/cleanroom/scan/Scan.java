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
 * A look at one version of a dataset ({@code baseVersion}, the current version when its SCAN job starts): the job
 * reads the data and stores what it found ({@link ScanResult}). It never changes the data; an action can use what it
 * found while that version is current. What it looks for depends on its type ({@link ScanKind}). A dataset can have any
 * number of open scans, each shown in its own tab until the user closes it ({@link #discard}). A scan starts as a draft,
 * whose columns the user chooses in its tab ({@link #rescope}), and is queued when the user starts it ({@link #start}).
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

	/** The version it looks at; null while its job is queued. */
	private @Nullable Integer baseVersion;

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
	 * A new draft: nothing is queued until the user starts it.
	 *
	 * @param scope the positions of the columns to look at; null for every column
	 */
	static Scan draft(Dataset dataset, ScanType type, @Nullable List<Integer> scope) {
		Scan scan = new Scan();
		scan.id = UUID.randomUUID();
		scan.datasetId = dataset.getId();
		scan.type = type;
		scan.status = ScanStatus.DRAFT;
		scan.scope = scope;
		return scan;
	}

	public boolean isDraft() {
		return status == ScanStatus.DRAFT;
	}

	/** The user chose other columns in its draft. */
	void rescope(@Nullable List<Integer> scope) {
		this.scope = scope;
	}

	/** The user started it: its job is about to be queued, and it looks at the version current when the job starts. */
	void start() {
		this.status = ScanStatus.SCANNING;
	}

	/** Whether it looked at the column at this position. */
	public boolean covers(int position) {
		return scope == null || scope.contains(position);
	}

	/** Its job started on this version. */
	void looksAt(int version) {
		this.baseVersion = version;
	}

	/** Whether it can be used on this version: it is SCANNED and looked at it. */
	public boolean isUsableOn(int version) {
		return status == ScanStatus.SCANNED && baseVersion != null && baseVersion == version;
	}

	/** Stores what its job found, unless the user closed it meanwhile. */
	void scanned(ScanResult result) {
		if (status != ScanStatus.SCANNING)
			return;
		this.result = result;
		this.status = ScanStatus.SCANNED;
	}

	/** The user closed its tab. */
	void discard() {
		this.status = ScanStatus.DISCARDED;
	}

	/**
	 * The user undid closing its tab: a scan that had finished is as it was (SCANNED or FAILED); one closed while it
	 * was queued or running is SCANNING again and needs a new job, which looks at the version current when it starts.
	 *
	 * @return whether it needs a new job
	 */
	boolean reopen() {
		if (status != ScanStatus.DISCARDED)
			return false;
		if (result != null) {
			status = ScanStatus.SCANNED;
			return false;
		}
		if (message != null) {
			status = ScanStatus.FAILED;
			return false;
		}
		status = ScanStatus.SCANNING;
		baseVersion = null;
		return true;
	}

	/** Its job failed (or its worker stopped responding); nothing else is affected. */
	public void failed(String message) {
		if (status != ScanStatus.SCANNING)
			return;
		this.status = ScanStatus.FAILED;
		this.message = message;
	}

}
