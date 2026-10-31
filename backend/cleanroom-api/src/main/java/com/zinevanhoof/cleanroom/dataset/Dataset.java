package com.zinevanhoof.cleanroom.dataset;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Dataset {

	@Id
	private UUID id;

	private UUID ownerId;

	private String name;

	private String fileFormat;

	private String contentType;

	private long sizeBytes;

	private String objectKey;

	@Enumerated(EnumType.STRING)
	private DatasetStatus status;

	private String lakeTable;

	private Long lakeSnapshotId;

	private Instant createdAt;

	private Instant updatedAt;

	/** A new dataset whose file is about to be uploaded to {@code {ownerId}/{id}/original.{fileFormat}}. */
	static Dataset awaitingUpload(UUID ownerId, String name, String fileFormat, String contentType, long sizeBytes) {
		Dataset dataset = new Dataset();
		dataset.id = UUID.randomUUID();
		dataset.ownerId = ownerId;
		dataset.name = name;
		dataset.fileFormat = fileFormat;
		dataset.contentType = contentType;
		dataset.sizeBytes = sizeBytes;
		dataset.objectKey = "%s/%s/original.%s".formatted(ownerId, dataset.id, fileFormat);
		dataset.status = DatasetStatus.AWAITING_UPLOAD;
		dataset.createdAt = Instant.now();
		dataset.updatedAt = dataset.createdAt;
		return dataset;
	}

	void markUploaded() {
		if (status != DatasetStatus.AWAITING_UPLOAD)
			throw new IllegalStateException("Dataset " + id + " is " + status + ", not AWAITING_UPLOAD");
		status = DatasetStatus.UPLOADED;
		updatedAt = Instant.now();
	}

	void failed() {
		status = DatasetStatus.FAILED;
		updatedAt = Instant.now();
	}

}
