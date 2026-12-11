package com.zinevanhoof.cleanroom.action.setnull;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.action.ActionKind;
import com.zinevanhoof.cleanroom.action.ActionType;
import com.zinevanhoof.cleanroom.action.Selection.Values.ColumnValues;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits.Committed;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.duckdb.LakeUpdates;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * SET_NULL: the chosen values become NULL, e.g. disguised nulls found by a scan. One UPDATE per chosen column in one
 * commit; only those columns are profiled again.
 */
@Component
class SetNull implements ActionKind<SetNullParams> {

	@Override
	public ActionType type() {
		return ActionType.SET_NULL;
	}

	@Override
	public Class<SetNullParams> paramsType() {
		return SetNullParams.class;
	}

	@Override
	public void validate(Action action, DatasetVersion base, SetNullParams params) {
		if (params.selection() == null)
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request", "Choose the values to set to empty");
		params.selection().check(base);
	}

	@Override
	public String applying(SetNullParams params) {
		return "Setting values to empty";
	}

	@Override
	public Committed commit(DuckDbSession session, LakeTable table, Action action, DatasetVersion base,
			SetNullParams params) throws Exception {
		return LakeCommits.commit(session, action.getId(), "Set values to NULL", connection -> {
			long cells = 0;
			for (ColumnValues chosen : params.selection().columns())
				cells += LakeUpdates.setNull(connection, table, base.column(chosen.position()), chosen.values(), chosen.blanks());
			return cells;
		});
	}

	@Override
	public NewVersion newVersion(DatasetVersion base, SetNullParams params) {
		return new NewVersion.Changed(base.getColumns(), params.selection().positions());
	}

}
