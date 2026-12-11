package com.zinevanhoof.cleanroom.action;

import java.util.List;
import java.util.UUID;

import com.zinevanhoof.cleanroom.version.ColumnProfile;
import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.dataset.DatasetRepository;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeSnapshot;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.version.DatasetVersionRepository;
import com.zinevanhoof.cleanroom.job.JobStore;
import com.zinevanhoof.cleanroom.job.JobStore.Claim;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads and writes for APPLY jobs, each in its own short transaction. Results are only written together
 * with {@link JobStore#done}, which throws first when the claim is gone.
 */
@Component
@RequiredArgsConstructor
public class ActionStore {

	private final JobStore jobs;

	private final ActionRepository actions;

	private final DatasetVersionRepository versions;

	private final DatasetRepository datasets;

	/** A job's action with the version it works on, profiles loaded. */
	public record Context(Action action, DatasetVersion base) {
	}

	@Transactional(readOnly = true)
	public Context load(Claim claim) {
		Action action = actions.findById(claim.requireActionId()).orElseThrow();
		return new Context(action, versions.getWithProfiles(action.getDatasetId(), action.getBaseVersion()));
	}

	/** The version with its profiles loaded. */
	@Transactional(readOnly = true)
	public DatasetVersion version(UUID datasetId, int version) {
		return versions.getWithProfiles(datasetId, version);
	}

	/** The action's snapshot becomes the dataset's next version. */
	@Transactional
	public void applied(Claim claim, LakeSnapshot snapshot, long cellsChanged, List<LakeColumn> columns,
			List<ColumnProfile> profiles) {
		jobs.done(claim);
		Action action = actions.findById(claim.requireActionId()).orElseThrow();
		Dataset dataset = datasets.findById(claim.dataset().getId()).orElseThrow();
		action.applied(dataset.addVersion(action, snapshot, columns, profiles).getNumber(), cellsChanged);
	}

}
