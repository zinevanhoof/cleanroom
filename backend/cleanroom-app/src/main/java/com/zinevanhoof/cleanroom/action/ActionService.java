package com.zinevanhoof.cleanroom.action;

import java.util.UUID;

import com.zinevanhoof.cleanroom.action.restore.RestoreParams;
import com.zinevanhoof.cleanroom.action.setvalue.SetValueParams;
import com.zinevanhoof.cleanroom.action.setvalue.SetValuePreview;
import com.zinevanhoof.cleanroom.api.action.ActionResponse;
import com.zinevanhoof.cleanroom.api.action.PreviewResponse;
import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.dataset.DatasetRepository;
import com.zinevanhoof.cleanroom.dataset.DatasetStatus;
import com.zinevanhoof.cleanroom.job.JobScheduler;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.version.DatasetVersionRepository;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Drafting, applying and reading actions, the same way for every type; what a type does is its {@link ActionKind}.
 * A SET_VALUE action is a draft first: the user builds it in its own tab (it is stored, so the tab survives the
 * browser closing) and applies it, which checks it on the current version and queues its APPLY job after the
 * dataset's other jobs. A RESTORE is applied right away. Queuing takes the owner's job lock first (see
 * {@link JobScheduler}).
 */
@Service
@RequiredArgsConstructor
@Transactional
public class ActionService {

	private final DatasetRepository datasets;

	private final ActionRepository actions;

	private final DatasetVersionRepository versions;

	private final ActionKinds kinds;

	private final JobScheduler scheduler;

	private final SetValuePreview previews;

	/** A new draft with what the user picked so far; nothing is checked until it is applied. */
	public ActionResponse draft(UUID ownerId, UUID datasetId, ActionParams params) {
		Dataset dataset = ready(ownerId, datasetId);
		ActionType type = typeOf(params);
		// Flushed so Hibernate has set createdAt for the response.
		return ActionResponse.from(actions.saveAndFlush(Action.draft(dataset, type, params)));
	}

	/** Replaces a draft's params. */
	public ActionResponse update(UUID ownerId, UUID datasetId, UUID actionId, ActionParams params) {
		owned(ownerId, datasetId);
		Action action = draft(datasetId, actionId);
		if (typeOf(params) != action.getType())
			throw invalid("These parameters are not for a %s action".formatted(action.getType()));
		action.edit(params);
		return ActionResponse.from(actions.saveAndFlush(action));
	}

	/**
	 * Deletes an action the user closed the tab of: a draft, or one whose APPLY job is still queued (its job is taken
	 * out of the queue). One that is being applied cannot be stopped, since it may already have written to the lake:
	 * 409 {@code already_applying}.
	 */
	public void delete(UUID ownerId, UUID datasetId, UUID actionId) {
		scheduler.lock(ownerId);
		owned(ownerId, datasetId);
		Action action = actions.findByIdAndDatasetId(actionId, datasetId).orElseThrow(ApiException::notFound);
		if (action.getStatus() == ActionStatus.APPLYING) {
			if (!scheduler.cancelQueuedApply(actionId))
				throw new ApiException(HttpStatus.CONFLICT, "already_applying",
						"This is already being applied and can't be stopped; undo it from its new version instead");
		}
		else if (!action.isDraft()) {
			throw new ApiException(HttpStatus.CONFLICT, "not_a_draft",
					"This action is %s, so it can no longer be closed".formatted(action.getStatus().name().toLowerCase()));
		}
		actions.delete(action);
	}

	/**
	 * Applies a draft to the current version: its params are checked there (400, or 409 {@code stale_input} when a part
	 * was made on another version) and its APPLY job is queued after the dataset's other jobs.
	 */
	public ActionResponse apply(UUID ownerId, UUID datasetId, UUID actionId) {
		scheduler.lock(ownerId);
		Dataset dataset = ready(ownerId, datasetId);
		Action action = draft(datasetId, actionId);
		DatasetVersion current = dataset.requireCurrentVersion();
		kinds.validate(action, current);
		action.applying(current.getNumber());
		scheduler.apply(dataset, action);
		return ActionResponse.from(action);
	}

	/** Makes a new version with an older version's data, so a restore can itself be undone; applied right away. */
	public ActionResponse restore(UUID ownerId, UUID datasetId, int version) {
		scheduler.lock(ownerId);
		Dataset dataset = ready(ownerId, datasetId);
		RestoreParams params = new RestoreParams(version);
		Action action = Action.start(dataset, ActionType.RESTORE, params);
		kinds.validate(action, dataset.requireCurrentVersion());
		action = actions.saveAndFlush(action);
		scheduler.apply(dataset, action);
		return ActionResponse.from(action);
	}

	@Transactional(readOnly = true)
	public ActionResponse get(UUID ownerId, UUID datasetId, UUID actionId) {
		owned(ownerId, datasetId);
		return ActionResponse.from(actions.findByIdAndDatasetId(actionId, datasetId).orElseThrow(ApiException::notFound));
	}

	/**
	 * What a SET_VALUE input selects on a version and what its value would change, with the problems applying it there
	 * would run into.
	 *
	 * @param version the current version when null
	 */
	@Transactional(readOnly = true)
	public PreviewResponse preview(UUID ownerId, UUID datasetId, @Nullable Integer version, SetValueParams params) {
		Dataset dataset = ready(ownerId, datasetId);
		DatasetVersion found = version == null || version == dataset.requireCurrentVersion().getNumber()
				? dataset.requireCurrentVersion()
				: versions.findByDatasetIdAndNumber(datasetId, version).orElseThrow(ApiException::notFound);
		return previews.preview(datasetId, found, params);
	}

	private static ActionType typeOf(ActionParams params) {
		if (params instanceof SetValueParams)
			return ActionType.SET_VALUE;
		throw invalid("Only Set value(s) actions can be drafted; restore a version from the history");
	}

	private Action draft(UUID datasetId, UUID actionId) {
		Action action = actions.findByIdAndDatasetId(actionId, datasetId).orElseThrow(ApiException::notFound);
		if (!action.isDraft())
			throw new ApiException(HttpStatus.CONFLICT, "not_a_draft",
					"This action is %s, so it can no longer be changed".formatted(action.getStatus().name().toLowerCase()));
		return action;
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "invalid_request", message);
	}

	private Dataset ready(UUID ownerId, UUID datasetId) {
		Dataset dataset = owned(ownerId, datasetId);
		if (dataset.getStatus() != DatasetStatus.AWAITING_REVIEW || dataset.getCurrentVersion() == null)
			throw new ApiException(HttpStatus.CONFLICT, "dataset_not_ready", "This dataset is not ready yet");
		return dataset;
	}

	private Dataset owned(UUID ownerId, UUID datasetId) {
		return datasets.findByIdAndOwnerId(datasetId, ownerId).orElseThrow(ApiException::notFound);
	}

}
