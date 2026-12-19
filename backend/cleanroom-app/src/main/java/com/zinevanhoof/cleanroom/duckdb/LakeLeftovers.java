package com.zinevanhoof.cleanroom.duckdb;

import static com.zinevanhoof.cleanroom.lake.Sql.identifier;
import static com.zinevanhoof.cleanroom.lake.Sql.literal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Writes to a lake table that no version is made of: an APPLY job that failed after its commit (profiling threw, the
 * worker died and the reaper gave up) leaves its snapshot as the table's latest data while the dataset stays on its
 * version. An UPDATE always changes the latest data, so an action that updates cells would quietly carry that change
 * into its version. Such an action stages the base version's values of the rows changed since ({@link #stage}, before
 * its commit) and puts them back first inside its commit ({@link #revert}), so its version is its base plus its own
 * change, still one snapshot, and the rowids stay as they were (row ranges of the base still point at the same cells).
 * <p>
 * Only changed cells can be put back this way. Leftovers that inserted or deleted rows (a rewrite, e.g. a failed
 * restore) gave the rows new rowids, which cannot be given back; then {@link #stage} fails with what to do: a restore
 * rewrites all rows anyway, so it needs no undoing ({@code LakeRewrite}). An action that rewrites the table does not
 * call this.
 */
public final class LakeLeftovers {

	/** The base version's rows that leftovers changed, as {@code (rid, r)} with the row as a struct, in the job's DuckDB. */
	private static final String STAGED = "leftover_rows";

	private final LakeTable table;

	private final List<LakeColumn> columns;

	private final long rows;

	private LakeLeftovers(LakeTable table, List<LakeColumn> columns, long rows) {
		this.table = table;
		this.columns = columns;
		this.rows = rows;
	}

	/**
	 * Looks for writes to the table after the base snapshot and stages the base's values of the rows they changed.
	 * Before the commit: inside its transaction, reading the lake sees the transaction's own writes.
	 *
	 * @param baseSnapshotId the snapshot of the version the action is applied to
	 * @param baseNumber     that version's number, for the message
	 * @param baseColumns    that version's columns
	 * @throws IllegalStateException when the leftovers changed columns or which rows there are
	 */
	public static LakeLeftovers stage(DuckDbSession session, LakeTable table, long baseSnapshotId, int baseNumber,
			List<LakeColumn> baseColumns) throws SQLException {
		long latest = LakeTable.currentSnapshot(session);
		if (latest <= baseSnapshotId)
			return new LakeLeftovers(table, baseColumns, 0);
		String changes = "ducklake_table_changes(%s, 'main', %s, %d, %d)".formatted(literal(DuckDbSession.LAKE),
				literal(table.name()), baseSnapshotId + 1, latest);
		boolean rewritten;
		long changed;
		try (PreparedStatement statement = session.connection().prepareStatement("""
				SELECT coalesce(bool_or(change_type NOT IN ('update_preimage', 'update_postimage')), false),
					count(DISTINCT rowid) FROM %s""".formatted(changes));
				ResultSet result = statement.executeQuery()) {
			result.next();
			rewritten = result.getBoolean(1);
			changed = result.getLong(2);
		}
		if (rewritten || (changed > 0 && !table.describe(session).equals(baseColumns)))
			throw new IllegalStateException(("An earlier apply that failed rewrote this dataset's rows after version %d, "
					+ "which can't be undone here. Restore an older version and then version %d again (a restore writes every "
					+ "row anew), then apply this again.").formatted(baseNumber, baseNumber));
		if (changed == 0)
			return new LakeLeftovers(table, baseColumns, 0);
		session.execute("CREATE OR REPLACE TABLE %s AS SELECT rowid AS rid, %s AS r FROM %s WHERE rowid IN (SELECT rowid FROM %s)"
			.formatted(STAGED, identifier(table.name()), table.sqlAt(baseSnapshotId), changes));
		return new LakeLeftovers(table, baseColumns, changed);
	}

	/** How many rows leftovers changed; 0 when there are none. */
	public long rows() {
		return rows;
	}

	/** Inside the commit, before the action's own writes: puts the staged rows' base values back, by rowid. */
	public void revert(Connection connection) throws SQLException {
		if (rows == 0)
			return;
		String set = columns.stream()
			.map(column -> "%s = s.r.%s".formatted(column.sql(), identifier(column.name())))
			.collect(Collectors.joining(", "));
		try (Statement statement = connection.createStatement()) {
			statement.executeUpdate("UPDATE %s SET %s FROM %s s WHERE %s.rowid = s.rid".formatted(table.sql(), set, STAGED,
					table.sql()));
		}
	}

}
