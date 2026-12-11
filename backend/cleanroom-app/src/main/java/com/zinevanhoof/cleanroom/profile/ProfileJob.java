package com.zinevanhoof.cleanroom.profile;

import java.util.List;

import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSessions;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeSnapshot;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.job.JobHandler;
import com.zinevanhoof.cleanroom.job.JobStore;
import com.zinevanhoof.cleanroom.job.JobStore.Claim;
import com.zinevanhoof.cleanroom.job.JobType;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Runs a PROFILE job: load the upload into the lake as the dataset's version 1, profile it and store the profile. */
@Component
@RequiredArgsConstructor
class ProfileJob implements JobHandler {

	private final JobStore jobs;

	private final DuckDbSessions sessions;

	private final DatasetIngestor ingestor;

	private final DatasetProfiler profiler;

	private final ProfileStore store;

	@Override
	public JobType type() {
		return JobType.PROFILE;
	}

	@Override
	public void run(Claim claim) throws Exception {
		Dataset dataset = claim.dataset();
		jobs.progress(claim, 5, "Loading into the lake");
		LakeTable table = LakeTable.of(dataset.getId());
		try (DuckDbSession session = sessions.open()) {
			LakeSnapshot snapshot = ingestor.ingest(session, table, dataset.getObjectKey(), dataset.getFileFormat());
			List<LakeColumn> columns = table.describe(session);
			jobs.progress(claim, 30, "Profiling columns");
			List<ColumnProfile> profiles = profiler.profile(session, table, columns, snapshot.rowCount(), (done, total) ->
				jobs.progress(claim, 30 + 65 * done / total, "Profiled %d of %d columns".formatted(done, total)));
			store.complete(claim, snapshot, columns, profiles);
		}
	}

}
