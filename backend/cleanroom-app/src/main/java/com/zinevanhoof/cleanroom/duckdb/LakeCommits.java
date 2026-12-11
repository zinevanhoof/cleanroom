package com.zinevanhoof.cleanroom.duckdb;

import static com.zinevanhoof.cleanroom.lake.Sql.literal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;


/**
 * Writes an action as one DuckLake transaction (one snapshot) tagged with the action's id, so a retried APPLY job can
 * tell that a crashed attempt already committed it and reuse that snapshot instead of applying twice.
 */
public final class LakeCommits {

	/** A committed action: its snapshot and how many cells it changed. */
	public record Committed(long snapshotId, long cellsChanged) {
	}

	/** The writes of one action; returns the number of changed cells. */
	@FunctionalInterface
	public interface Writes {

		long run(Connection connection) throws SQLException;

	}

	private LakeCommits() {
	}

	/** The snapshot an earlier attempt of this action committed, if any. */
	public static Optional<Committed> find(DuckDbSession session, UUID actionId) throws SQLException {
		try (PreparedStatement statement = session.connection().prepareStatement("""
				SELECT snapshot_id, CAST(json_extract_string(commit_extra_info, '$.cellsChanged') AS BIGINT) AS cells
				FROM ducklake_snapshots(?)
				WHERE json_extract_string(commit_extra_info, '$.actionId') = ?""")) {
			statement.setString(1, DuckDbSession.LAKE);
			statement.setString(2, actionId.toString());
			try (ResultSet result = statement.executeQuery()) {
				return result.next() ? Optional.of(new Committed(result.getLong(1), result.getLong(2))) : Optional.empty();
			}
		}
	}

	/** Runs the writes in one transaction, tags it with the action and returns the new snapshot. */
	public static Committed commit(DuckDbSession session, UUID actionId, String message, Writes writes) throws SQLException {
		Connection connection = session.connection();
		connection.setAutoCommit(false);
		try {
			long cells = writes.run(connection);
			session.execute("CALL %s.set_commit_message('cleanroom', %s, extra_info => %s)".formatted(DuckDbSession.LAKE,
					literal(message), literal("{\"actionId\":\"%s\",\"cellsChanged\":%d}".formatted(actionId, cells))));
			connection.commit();
		}
		catch (SQLException | RuntimeException e) {
			connection.rollback();
			throw e;
		}
		finally {
			connection.setAutoCommit(true);
		}
		return find(session, actionId).orElseThrow(() -> new IllegalStateException("Commit of action " + actionId + " not found"));
	}

}
