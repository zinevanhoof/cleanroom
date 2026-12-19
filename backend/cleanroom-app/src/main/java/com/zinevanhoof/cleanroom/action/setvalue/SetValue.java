package com.zinevanhoof.cleanroom.action.setvalue;

import java.util.Map;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.action.ActionKind;
import com.zinevanhoof.cleanroom.action.ActionType;
import com.zinevanhoof.cleanroom.duckdb.CellMatch;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits;
import com.zinevanhoof.cleanroom.duckdb.LakeLeftovers;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits.Committed;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.duckdb.LakeUpdates;
import com.zinevanhoof.cleanroom.duckdb.LakeUpdates.SqlValue;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * SET_VALUE: the cells its input selects get one value: NULL, blank text, or a typed value (cast to the column's type
 * for columns that are not VARCHAR). The input is a list of parts ({@code Part}): values per column (from a scan, the
 * grid or typed), and ranges of rows and columns from the grid. One UPDATE per touched column in one commit, each only
 * changing cells that do not have the value yet; only those columns are profiled again. Leftovers of an apply that
 * failed after its commit are put back to the base's values first, in the same commit ({@link LakeLeftovers}).
 */
@Component
@RequiredArgsConstructor
class SetValue implements ActionKind<SetValueParams> {

	private final SetValueChecks checks;

	@Override
	public ActionType type() {
		return ActionType.SET_VALUE;
	}

	@Override
	public Class<SetValueParams> paramsType() {
		return SetValueParams.class;
	}

	@Override
	public void validate(Action action, DatasetVersion base, SetValueParams params) {
		checks.problems(action.getDatasetId(), base, params, true).stream()
			.findFirst()
			.ifPresent(problem -> {
				throw problem.toException();
			});
	}

	@Override
	public String applying(SetValueParams params) {
		return "Setting values";
	}

	@Override
	public Committed commit(DuckDbSession session, LakeTable table, Action action, DatasetVersion base,
			SetValueParams params) throws Exception {
		Map<LakeColumn, CellMatch> matches = SetValueInput.matches(base, params.parts());
		LakeLeftovers leftovers = LakeLeftovers.stage(session, table, base.getSnapshot().snapshotId(), base.getNumber(),
				base.getColumns());
		return LakeCommits.commit(session, action.getId(), base.getSnapshot().snapshotId(), "Set values", connection -> {
			leftovers.revert(connection);
			long cells = 0;
			for (Map.Entry<LakeColumn, CellMatch> match : matches.entrySet()) {
				SqlValue value = SetValueInput.sqlValue(match.getKey(), params.newValue());
				if (value == null)
					throw new IllegalStateException("Action " + action.getId() + " has no value");
				cells += LakeUpdates.set(connection, table, match.getKey(), match.getValue(), value);
			}
			return cells;
		});
	}

	@Override
	public NewVersion newVersion(DatasetVersion base, SetValueParams params) {
		return new NewVersion.Changed(base.getColumns(), SetValueInput.positions(base, params.parts()));
	}

}
