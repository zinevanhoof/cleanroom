package com.zinevanhoof.cleanroom.duckdb;

import static com.zinevanhoof.cleanroom.lake.Sql.literal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;


/**
 * Writes an action as one DuckLake transaction (one snapshot) tagged with the action's id and the snapshot it was
 * written on top of, so a retried APPLY job can tell that a crashed attempt already committed it on the version it is
 * applied to now and reuse that snapshot instead of applying twice. A commit of the action on another version is not
 * reused: it is a leftover that a later action undid or will undo ({@link LakeLeftovers}), and the action is written
 * again.
 */
public final class LakeCommits {

	/**
	 * A committed action.
	 *
	 * @param baseSnapshotId the snapshot it was written on top of: its base version's
	 */
	public record Committed(long snapshotId, long cellsChanged, long baseSnapshotId) {
	}

	/** The writes of one action; returns the number of changed cells. */
	@FunctionalInterface
	public interface Writes {

		long run(Connection connection) throws SQLException;

	}

	private LakeCommits() {
	}

	/**
	 * The snapshot an earlier attempt of this action committed on top of the base snapshot, if any.
	 *
	 * @param baseSnapshotId the snapshot of the version the action is applied to
	 */
	public static Optional<Committed> find(DuckDbSession session, UUID actionId, long baseSnapshotId) throws SQLException {
		try (PreparedStatement statement = session.connection().prepareStatement("""
				SELECT snapshot_id, CAST(json_extract_string(commit_extra_info, '$.cellsChanged') AS BIGINT) AS cells,
					CAST(json_extract_string(commit_extra_info, '$.baseSnapshotId') AS BIGINT) AS base
				FROM ducklake_snapshots(?)
				WHERE json_extract_string(commit_extra_info, '$.actionId') = ?
					AND CAST(json_extract_string(commit_extra_info, '$.baseSnapshotId') AS BIGINT) = ?
				ORDER BY snapshot_id DESC LIMIT 1""")) {
			statement.setString(1, DuckDbSession.LAKE);
			statement.setString(2, actionId.toString());
			statement.setLong(3, baseSnapshotId);
			try (ResultSet result = statement.executeQuery()) {
				return result.next() ? Optional.of(new Committed(result.getLong(1), result.getLong(2), result.getLong(3)))
						: Optional.empty();
			}
		}
	}

	/**
	 * Runs the writes in one transaction, tags it with the action and returns the new snapshot. When they changed
	 * nothing DuckLake makes no snapshot, and the base snapshot is returned: the new version has the same data.
	 *
	 * @param baseSnapshotId the snapshot of the version the action is applied to
	 */
	public static Committed commit(DuckDbSession session, UUID actionId, long baseSnapshotId, String message, Writes writes)
			throws SQLException {
		Connection connection = session.connection();
		connection.setAutoCommit(false);
		long cells;
		try {
			cells = writes.run(connection);
			session.execute("CALL %s.set_commit_message('cleanroom', %s, extra_info => %s)".formatted(DuckDbSession.LAKE,
					literal(message), literal("{\"actionId\":\"%s\",\"cellsChanged\":%d,\"baseSnapshotId\":%d}".formatted(actionId, cells, baseSnapshotId))));
			connection.commit();
		}
		catch (SQLException | RuntimeException e) {
			connection.rollback();
			throw e;
		}
		finally {
			connection.setAutoCommit(true);
		}
		// DuckLake makes no snapshot for a transaction that changed nothing: the data is the base's.
		Optional<Committed> committed = find(session, actionId, baseSnapshotId);
		if (committed.isEmpty() && cells == 0)
			return new Committed(baseSnapshotId, 0, baseSnapshotId);
		return committed.orElseThrow(() -> new IllegalStateException("Commit of action " + actionId + " not found"));
	}

}
