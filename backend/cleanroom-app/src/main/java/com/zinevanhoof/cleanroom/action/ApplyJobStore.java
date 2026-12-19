package com.zinevanhoof.cleanroom.action;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.zinevanhoof.cleanroom.version.ColumnProfile;
import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.dataset.DatasetRepository;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeSnapshot;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.version.DatasetVersionRepository;
import com.zinevanhoof.cleanroom.job.JobClaims;
import com.zinevanhoof.cleanroom.job.JobClaims.Claim;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads and writes for APPLY jobs, each in its own short transaction. Results are only written together
 * with {@link JobClaims#done}, which throws first when the claim is gone.
 */
@Component
@RequiredArgsConstructor
public class ApplyJobStore {

	private final JobClaims jobs;

	private final ActionRepository actions;

	private final DatasetVersionRepository versions;

	private final DatasetRepository datasets;

	private final ActionKinds kinds;

	/** A job's action with the version it works on, profiles loaded. */
	public record Context(Action action, DatasetVersion base) {
	}

	/**
	 * The action and the version it is applied to. When an earlier queued action made a version since it was applied,
	 * it moves on to that version if its input allows (nothing in it is bound to a version, see
	 * {@link ActionParams#boundToVersion}) and it still checks out there; otherwise this throws, which fails the job
	 * (and makes a SET_VALUE action a draft again, with the reason).
	 */
	@Transactional
	public Context load(Claim claim) {
		Action action = actions.findById(claim.requireActionId()).orElseThrow();
		DatasetVersion current = datasets.findById(action.getDatasetId()).orElseThrow().requireCurrentVersion();
		Integer base = action.getBaseVersion();
		if (base == null)
			throw new IllegalStateException("Action " + action.getId() + " has no base version");
		if (current.getNumber() != base) {
			if (action.getParams().boundToVersion())
				throw new IllegalStateException(("Version %d was made while this waited, and part of what it changes was "
						+ "picked on version %d. Scan or select again.").formatted(current.getNumber(), base));
			kinds.validate(action, current);
			action.rebase(current.getNumber());
		}
		return new Context(action, versions.getWithProfiles(action.getDatasetId(), action.getBaseVersion()));
	}

	/** The version, without its profiles. */
	@Transactional(readOnly = true)
	public DatasetVersion version(UUID datasetId, int version) {
		return versions.findByDatasetIdAndNumber(datasetId, version)
			.orElseThrow(() -> new IllegalStateException("Dataset " + datasetId + " has no version " + version));
	}

	/**
	 * The action's snapshot becomes the dataset's next version. Its profiles are those of version {@code profilesOf},
	 * shared, except for the columns profiled again, whose new profiles are saved with it (and their shapes).
	 *
	 * @param reprofiled the new profiles by column position
	 */
	@Transactional
	public void applied(Claim claim, LakeSnapshot snapshot, long cellsChanged, List<LakeColumn> columns, int profilesOf,
			Map<Integer, ColumnProfile> reprofiled) {
		jobs.done(claim);
		Action action = actions.findById(claim.requireActionId()).orElseThrow();
		Dataset dataset = datasets.findById(claim.dataset().getId()).orElseThrow();
		List<ColumnProfile> profiles = new ArrayList<>(versions.getWithProfiles(dataset.getId(), profilesOf).getProfiles());
		reprofiled.forEach(profiles::set);
		action.applied(dataset.addVersion(action, snapshot, columns, profiles).getNumber(), cellsChanged);
	}

}
