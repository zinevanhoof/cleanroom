package com.zinevanhoof.cleanroom.action.replace;

import java.sql.SQLException;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.action.ActionKind;
import com.zinevanhoof.cleanroom.action.ActionType;
import com.zinevanhoof.cleanroom.action.Selection;
import com.zinevanhoof.cleanroom.action.Selection.Values.ColumnValues;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits.Committed;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.duckdb.LakeUpdates;
import com.zinevanhoof.cleanroom.storage.LakeReader;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * REPLACE: the chosen values become one other value, e.g. disguised nulls found by a scan become "unknown". For a
 * column that is not VARCHAR the replacement must cast to its type, which is checked before the job is queued. One
 * UPDATE per chosen column in one commit; only those columns are profiled again.
 */
@Component
@RequiredArgsConstructor
class Replace implements ActionKind<ReplaceParams> {

	private final LakeReader lake;

	@Override
	public ActionType type() {
		return ActionType.REPLACE;
	}

	@Override
	public Class<ReplaceParams> paramsType() {
		return ReplaceParams.class;
	}

	@Override
	public void validate(Action action, DatasetVersion base, ReplaceParams params) {
		if (params.selection() == null)
			throw invalid("Choose the values to replace");
		params.selection().check(base);
		String replacement = params.replacement();
		if (replacement == null || replacement.isEmpty() || replacement.length() > Selection.Values.MAX_VALUE_LENGTH)
			throw invalid("The replacement must be 1 to %d characters".formatted(Selection.Values.MAX_VALUE_LENGTH));
		for (ColumnValues chosen : params.selection().columns()) {
			LakeColumn column = base.column(chosen.position());
			if (chosen.values().contains(column.isText() ? replacement.trim() : replacement))
				throw invalid("'%s' is both replaced and the replacement in column %s".formatted(replacement, column.name()));
			if (!column.isText() && !castable(replacement, column))
				throw invalid("'%s' is not a valid %s for column %s".formatted(replacement, column.type(), column.name()));
		}
	}

	@Override
	public String applying(ReplaceParams params) {
		return "Replacing values";
	}

	@Override
	public Committed commit(DuckDbSession session, LakeTable table, Action action, DatasetVersion base,
			ReplaceParams params) throws Exception {
		return LakeCommits.commit(session, action.getId(), "Replace values", connection -> {
			long cells = 0;
			for (ColumnValues chosen : params.selection().columns())
				cells += LakeUpdates.replace(connection, table, base.column(chosen.position()), chosen.values(),
						chosen.blanks(), params.replacement());
			return cells;
		});
	}

	@Override
	public NewVersion newVersion(DatasetVersion base, ReplaceParams params) {
		return new NewVersion.Changed(base.getColumns(), params.selection().positions());
	}

	private boolean castable(String value, LakeColumn column) {
		try {
			return lake.castable(value, column.type());
		}
		catch (SQLException e) {
			throw new IllegalStateException("Could not check '%s' against %s".formatted(value, column.type()), e);
		}
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "invalid_request", message);
	}

}
