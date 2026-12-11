package com.zinevanhoof.cleanroom.dataset;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeSnapshot;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.jspecify.annotations.Nullable;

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

	/** The latest version; null until the upload is in the lake. Only {@link #addVersion} changes it. */
	@OneToOne(fetch = FetchType.LAZY, cascade = CascadeType.PERSIST)
	@JoinColumn(name = "current_version_id")
	private @Nullable DatasetVersion currentVersion;

	/** Set by Hibernate when the row is inserted (at flush, so null on a dataset that is not yet saved). */
	@CreationTimestamp
	@Column(updatable = false)
	private Instant createdAt;

	/** Set by Hibernate on insert and on every update that changes a column. */
	@UpdateTimestamp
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
		return dataset;
	}

	void markUploaded() {
		if (status != DatasetStatus.AWAITING_UPLOAD)
			throw new IllegalStateException("Dataset " + id + " is " + status + ", not AWAITING_UPLOAD");
		status = DatasetStatus.UPLOADED;
	}

	/**
	 * Makes the next version, which becomes the current one and is saved with this dataset.
	 *
	 * @param action   the action that made it; null for the upload, which is version 1
	 * @param columns  in column order
	 * @param profiles one per column, in the same order
	 */
	public DatasetVersion addVersion(@Nullable Action action, LakeSnapshot snapshot, List<LakeColumn> columns,
			List<ColumnProfile> profiles) {
		if ((action == null) != (currentVersion == null))
			throw new IllegalStateException("Only the upload makes version 1 of dataset " + id + ", and only actions later ones");
		int number = currentVersion == null ? 1 : currentVersion.getNumber() + 1;
		currentVersion = new DatasetVersion(id, number, action, snapshot, columns, profiles);
		status = DatasetStatus.AWAITING_REVIEW;
		return currentVersion;
	}

	public DatasetVersion requireCurrentVersion() {
		if (currentVersion == null)
			throw new IllegalStateException("Dataset " + id + " has no version yet");
		return currentVersion;
	}

	public void failed() {
		status = DatasetStatus.FAILED;
	}

}
