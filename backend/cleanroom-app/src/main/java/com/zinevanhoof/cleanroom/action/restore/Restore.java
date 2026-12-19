package com.zinevanhoof.cleanroom.action.restore;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.action.ActionKind;
import com.zinevanhoof.cleanroom.action.ActionType;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits.Committed;
import com.zinevanhoof.cleanroom.duckdb.LakeRewrite;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.version.DatasetVersionRepository;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * RESTORE: an older version's data becomes the new version, so a restore can itself be undone.
 * The table's rows become the target version's rows, in their order ({@link LakeRewrite}, so the table keeps its
 * history); the data equals the target's, so its columns and profiles are copied.
 */
@Component
@RequiredArgsConstructor
class Restore implements ActionKind<RestoreParams> {

	private final DatasetVersionRepository versions;

	@Override
	public ActionType type() {
		return ActionType.RESTORE;
	}

	@Override
	public Class<RestoreParams> paramsType() {
		return RestoreParams.class;
	}

	@Override
	public void validate(Action action, DatasetVersion base, RestoreParams params) {
		versions.findByDatasetIdAndNumber(action.getDatasetId(), params.targetVersion()).orElseThrow(ApiException::notFound);
		if (params.targetVersion() == base.getNumber())
			throw new ApiException(HttpStatus.CONFLICT, "already_current", "This is already the current version");
	}

	@Override
	public String applying(RestoreParams params) {
		return "Restoring version " + params.targetVersion();
	}

	@Override
	public Committed commit(DuckDbSession session, LakeTable table, Action action, DatasetVersion base,
			RestoreParams params) throws Exception {
		DatasetVersion target = versions.findByDatasetIdAndNumber(action.getDatasetId(), params.targetVersion()).orElseThrow();
		LakeRewrite.stage(session, "SELECT * FROM " + table.sqlAt(target.getSnapshot().snapshotId()) + " ORDER BY rowid");
		// On one thread, or the rewritten rows may get their rowids out of order (see singleThreaded).
		return session.singleThreaded(() -> LakeCommits.commit(session, action.getId(),
				base.getSnapshot().snapshotId(), "Restore version " + params.targetVersion(), connection -> LakeRewrite.replace(connection, table)));
	}

	@Override
	public NewVersion newVersion(DatasetVersion base, RestoreParams params) {
		return new NewVersion.SameAs(params.targetVersion());
	}

}
