package com.zinevanhoof.cleanroom.worker.dataset;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** The worker's view of a dataset: only the columns it reads or writes. The API owns the full entity. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Dataset {

	public static final String AWAITING_REVIEW = "AWAITING_REVIEW";

	public static final String FAILED = "FAILED";

	@Id
	private UUID id;

	private String fileFormat;

	private String objectKey;

	private String status;

	private String lakeTable;

	private Long lakeSnapshotId;

	private Instant updatedAt;

	public void profiled(String lakeTable, long lakeSnapshotId) {
		this.lakeTable = lakeTable;
		this.lakeSnapshotId = lakeSnapshotId;
		this.status = AWAITING_REVIEW;
		this.updatedAt = Instant.now();
	}

	public void failed() {
		this.status = FAILED;
		this.updatedAt = Instant.now();
	}

}
