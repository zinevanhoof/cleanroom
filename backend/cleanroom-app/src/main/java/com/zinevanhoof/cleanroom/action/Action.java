package com.zinevanhoof.cleanroom.action;

import java.time.Instant;
import java.util.UUID;

import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.scan.Scan;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * A change to a dataset. It is applied to {@code baseVersion}, the current version when it was started, and its APPLY
 * job makes the dataset's next version. What it does depends on its type ({@link ActionKind}) and its params.
 */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Action {

	@Id
	private UUID id;

	private UUID datasetId;

	@Enumerated(EnumType.STRING)
	private ActionType type;

	@Enumerated(EnumType.STRING)
	private ActionStatus status;

	private int baseVersion;

	/** The scan its selection came from, if any. */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "scan_id")
	private @Nullable Scan scan;

	/** What it does, which the APPLY job applies. */
	@JdbcTypeCode(SqlTypes.JSON)
	private ActionParams params;

	private @Nullable Integer resultVersion;

	private @Nullable Long cellsChanged;

	private @Nullable String message;

	/** Set by Hibernate when the row is inserted (at flush, so null on an action that is not yet saved). */
	@CreationTimestamp
	@Column(updatable = false)
	private Instant createdAt;

	/** Set by Hibernate on insert and on every update that changes a column. */
	@UpdateTimestamp
	private Instant updatedAt;

	/**
	 * A new action on the dataset's current version, about to be applied.
	 *
	 * @param scan the scan its selection came from, if any
	 */
	static Action start(Dataset dataset, ActionType type, ActionParams params, @Nullable Scan scan) {
		Action action = new Action();
		action.id = UUID.randomUUID();
		action.datasetId = dataset.getId();
		action.type = type;
		action.status = ActionStatus.APPLYING;
		action.baseVersion = dataset.requireCurrentVersion().getNumber();
		action.scan = scan;
		action.params = params;
		return action;
	}

	public void applied(int resultVersion, long cellsChanged) {
		this.resultVersion = resultVersion;
		this.cellsChanged = cellsChanged;
		this.status = ActionStatus.APPLIED;
		this.message = null;
	}

	/** Its job failed (or its worker stopped responding); the dataset's current version stays usable. */
	public void failed(String message) {
		this.status = ActionStatus.FAILED;
		this.message = message;
	}

}
