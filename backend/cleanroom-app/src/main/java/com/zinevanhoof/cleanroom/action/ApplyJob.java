package com.zinevanhoof.cleanroom.action;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.zinevanhoof.cleanroom.action.ActionKind.NewVersion;
import com.zinevanhoof.cleanroom.action.ActionStore.Context;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSessions;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits.Committed;
import com.zinevanhoof.cleanroom.duckdb.LakeSnapshot;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.job.JobHandler;
import com.zinevanhoof.cleanroom.job.JobStore;
import com.zinevanhoof.cleanroom.job.JobStore.Claim;
import com.zinevanhoof.cleanroom.job.JobType;
import com.zinevanhoof.cleanroom.profile.DatasetProfiler;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Runs an APPLY job, the same way for every action type: the action's kind writes it to the lake as one tagged
 * snapshot ({@link ActionKind#commit}; a retried job finds that snapshot instead, see {@link LakeCommits}), then the
 * snapshot is recorded as the dataset's next version with the profile its kind asks for ({@link NewVersion}).
 */
@Component
@RequiredArgsConstructor
class ApplyJob implements JobHandler {

	private final JobStore jobs;

	private final ActionStore store;

	private final ActionKinds kinds;

	private final DuckDbSessions sessions;

	private final DatasetProfiler profiler;

	@Override
	public JobType type() {
		return JobType.APPLY;
	}

	@Override
	public void run(Claim claim) throws Exception {
		Context context = store.load(claim);
		apply(claim, context, kinds.get(context.action().getType()));
	}

	private <P extends ActionParams> void apply(Claim claim, Context context, ActionKind<P> kind) throws Exception {
		Action action = context.action();
		P params = kind.paramsType().cast(Objects.requireNonNull(action.getParams(), "The action has no parameters"));
		DatasetVersion base = context.base();
		LakeTable table = LakeTable.of(claim.dataset().getId());
		jobs.progress(claim, 10, kind.applying(params));
		try (DuckDbSession session = sessions.open()) {
			Committed committed = LakeCommits.find(session, action.getId()).orElse(null);
			if (committed == null)
				committed = kind.commit(session, table, action, base, params);
			LakeSnapshot snapshot = table.snapshot(session, committed.snapshotId());

			switch (kind.newVersion(base, params)) {
				case NewVersion.Changed changed -> {
					jobs.progress(claim, 60, "Profiling the changed columns");
					List<LakeColumn> reprofiled = changed.positions().stream().map(changed.columns()::get).toList();
					List<ColumnProfile> profiles = new ArrayList<>(base.getProfiles());
					for (ColumnProfile profile : profiler.profile(session, table, reprofiled, snapshot.rowCount(), (done, total) -> {
					}))
						profiles.set(profile.position(), profile);
					store.applied(claim, snapshot, committed.cellsChanged(), changed.columns(), profiles);
				}
				case NewVersion.SameAs same -> {
					DatasetVersion source = store.version(claim.dataset().getId(), same.version());
					store.applied(claim, snapshot, committed.cellsChanged(), source.getColumns(), source.getProfiles());
				}
			}
		}
	}

}
