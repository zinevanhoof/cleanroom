package com.zinevanhoof.cleanroom.action;

import java.time.Instant;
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
 * A change to a dataset. A SET_VALUE action starts as a draft, which the user builds in its own tab; applying it (or
 * starting a RESTORE) queues its APPLY job, which makes the dataset's next version from {@code baseVersion}. What it
 * does depends on its type ({@link ActionKind}) and its params.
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

	/**
	 * The version it is applied to: the current one when it was applied, moved on when its job starts after an
	 * earlier queued action made a version (see {@code ApplyJobStore.load}); null while it is a draft.
	 */
	private @Nullable Integer baseVersion;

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

	/** A new draft, which the user builds before applying it. */
	static Action draft(Dataset dataset, ActionType type, ActionParams params) {
		Action action = new Action();
		action.id = UUID.randomUUID();
		action.datasetId = dataset.getId();
		action.type = type;
		action.status = ActionStatus.DRAFT;
		action.params = params;
		return action;
	}

	/** A new action on the dataset's current version, about to be applied right away (RESTORE). */
	static Action start(Dataset dataset, ActionType type, ActionParams params) {
		Action action = draft(dataset, type, params);
		action.applying(dataset.requireCurrentVersion().getNumber());
		return action;
	}

	public boolean isDraft() {
		return status == ActionStatus.DRAFT;
	}

	/** Replaces a draft's params. */
	void edit(ActionParams params) {
		this.params = params;
	}

	/** It is applied to this version: its APPLY job is about to be queued. */
	void applying(int baseVersion) {
		this.status = ActionStatus.APPLYING;
		this.baseVersion = baseVersion;
		this.message = null;
	}

	/** Its job starts after an earlier action made a version, which it is applied to instead. */
	void rebase(int baseVersion) {
		this.baseVersion = baseVersion;
	}

	public void applied(int resultVersion, long cellsChanged) {
		this.resultVersion = resultVersion;
		this.cellsChanged = cellsChanged;
		this.status = ActionStatus.APPLIED;
		this.message = null;
	}

	/**
	 * Its job failed (or its worker stopped responding); the dataset's current version stays usable. A SET_VALUE action
	 * becomes a draft again, with the reason, so the user can fix it and apply it again.
	 */
	public void failed(String message) {
		this.message = message;
		if (type == ActionType.SET_VALUE) {
			this.status = ActionStatus.DRAFT;
			this.baseVersion = null;
		}
		else
			this.status = ActionStatus.FAILED;
	}

}
