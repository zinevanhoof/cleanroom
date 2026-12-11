package com.zinevanhoof.cleanroom.duckdb;

import static com.zinevanhoof.cleanroom.lake.Sql.identifier;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A dataset's table in the lake.
 *
 * @param name e.g. {@code ds_0f3c...}
 */
public record LakeTable(String name) {

	public static LakeTable of(UUID datasetId) {
		return new LakeTable("ds_" + datasetId.toString().replace("-", ""));
	}

	/** The table (its latest version) as DuckDB SQL refers to it through the attached lake. */
	public String sql() {
		return DuckDbSession.LAKE + ".main." + identifier(name);
	}

	/** The table as it was at a lake snapshot. */
	public String sqlAt(long snapshotId) {
		return sql() + " AT (VERSION => " + snapshotId + ")";
	}

	/** The columns of the table's latest version, in order. */
	public List<LakeColumn> describe(DuckDbSession session) throws SQLException {
		List<LakeColumn> columns = new ArrayList<>();
		try (PreparedStatement statement = session.connection().prepareStatement("DESCRIBE " + sql());
				ResultSet result = statement.executeQuery()) {
			while (result.next())
				columns.add(new LakeColumn(columns.size(), result.getString("column_name"), result.getString("column_type")));
		}
		return columns;
	}

	/**
	 * The table's rows at a snapshot, after checking that their rowids are consecutive: the rows endpoint pages by rowid
	 * range. Inserting and updating keep this true; deleting single rows would not, so an action that removes rows
	 * rewrites the table instead (see {@code LakeRewrite}).
	 *
	 * @throws IllegalStateException when the rowids have gaps
	 */
	public LakeSnapshot snapshot(DuckDbSession session, long snapshotId) throws SQLException {
		try (PreparedStatement statement = session.connection()
			.prepareStatement("SELECT coalesce(min(rowid), 0), coalesce(max(rowid), -1), count(*) FROM " + sqlAt(snapshotId));
				ResultSet result = statement.executeQuery()) {
			result.next();
			long first = result.getLong(1);
			long last = result.getLong(2);
			long count = result.getLong(3);
			if (last - first + 1 != count)
				throw new IllegalStateException("The rows of %s at snapshot %d have rowids %d to %d with gaps (%d rows)"
					.formatted(name, snapshotId, first, last, count));
			return new LakeSnapshot(snapshotId, first, count);
		}
	}

	/** The lake's latest snapshot id. */
	public static long currentSnapshot(DuckDbSession session) throws SQLException {
		try (PreparedStatement statement = session.connection().prepareStatement("SELECT id FROM ducklake_current_snapshot(?)")) {
			statement.setString(1, DuckDbSession.LAKE);
			try (ResultSet result = statement.executeQuery()) {
				result.next();
				return result.getLong(1);
			}
		}
	}

}
