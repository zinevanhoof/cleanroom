package com.zinevanhoof.cleanroom.action;

import java.util.UUID;

import com.zinevanhoof.cleanroom.action.restore.RestoreParams;
import com.zinevanhoof.cleanroom.api.action.ActionResponse;
import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.dataset.DatasetRepository;
import com.zinevanhoof.cleanroom.dataset.DatasetStatus;
import com.zinevanhoof.cleanroom.job.JobScheduler;
import com.zinevanhoof.cleanroom.scan.Scan;
import com.zinevanhoof.cleanroom.scan.ScanRepository;
import com.zinevanhoof.cleanroom.scan.ScanStatus;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.version.DatasetVersionRepository;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Starting and reading actions, the same way for every type; what a type does is its {@link ActionKind}. Starting one
 * takes the owner's job lock first (see {@link JobScheduler}). An action is applied to the current version; its
 * selection may come from a scan of an older version while it still fits ({@link Selection#conflict}).
 */
@Service
@RequiredArgsConstructor
@Transactional
public class ActionService {

	private final DatasetRepository datasets;

	private final ActionRepository actions;

	private final ScanRepository scans;

	private final DatasetVersionRepository versions;

	private final ActionKinds kinds;

	private final JobScheduler scheduler;

	/**
	 * Starts an action on the current version: its params are checked and its APPLY job is queued.
	 *
	 * @param scanId the scan its selection came from, if any; it must be SCANNED, have looked at every selected column,
	 *               and its selection must still fit the current version (409 {@code stale_scan} otherwise)
	 */
	public ActionResponse start(UUID ownerId, UUID datasetId, ActionType type, @Nullable UUID scanId, ActionParams params) {
		scheduler.lock(ownerId);
		Dataset dataset = ready(ownerId, datasetId);
		DatasetVersion current = dataset.requireCurrentVersion();
		ActionKind<?> kind = kinds.get(type);
		Scan scan = scanId == null ? null : scans.findByIdAndDatasetId(scanId, datasetId).orElseThrow(ApiException::notFound);
		Action action = Action.start(dataset, type, params, scan);
		validate(kind, action, current, params);
		if (scan != null)
			checkScan(scan, params, current);
		// Flushed so Hibernate has set createdAt for the response.
		action = actions.saveAndFlush(action);
		scheduler.apply(dataset, action);
		return ActionResponse.from(action);
	}

	/** Makes a new version with an older version's data, so a restore can itself be undone. */
	public ActionResponse restore(UUID ownerId, UUID datasetId, int version) {
		return start(ownerId, datasetId, ActionType.RESTORE, null, new RestoreParams(version));
	}

	@Transactional(readOnly = true)
	public ActionResponse get(UUID ownerId, UUID datasetId, UUID actionId) {
		owned(ownerId, datasetId);
		return ActionResponse.from(actions.findByIdAndDatasetId(actionId, datasetId).orElseThrow(ApiException::notFound));
	}

	/** Checks that the params are this type's and lets its kind check them. */
	private static <P extends ActionParams> void validate(ActionKind<P> kind, Action action, DatasetVersion base,
			ActionParams params) {
		if (!kind.paramsType().isInstance(params))
			throw invalid("These parameters are not for a %s action".formatted(kind.type()));
		kind.validate(action, base, kind.paramsType().cast(params));
	}

	/** The scan the selection came from must be finished, cover every selected column and still fit the current version. */
	private void checkScan(Scan scan, ActionParams params, DatasetVersion current) {
		if (scan.getStatus() != ScanStatus.SCANNED)
			throw new ApiException(HttpStatus.CONFLICT, "scan_not_ready",
					"This scan is %s, so it cannot be used".formatted(scan.getStatus().name().toLowerCase()));
		Selection selection = params.selection();
		if (selection == null)
			throw invalid("This action does not use a scan");
		for (int position : selection.positions())
			if (!scan.covers(position))
				throw invalid("Column %s was not part of this scan".formatted(current.column(position).name()));
		DatasetVersion scanned = versions.findByDatasetIdAndNumber(scan.getDatasetId(), scan.getBaseVersion()).orElseThrow();
		selection.conflict(scanned, current).ifPresent(reason -> {
			throw new ApiException(HttpStatus.CONFLICT, "stale_scan", reason + ". Scan again.");
		});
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
