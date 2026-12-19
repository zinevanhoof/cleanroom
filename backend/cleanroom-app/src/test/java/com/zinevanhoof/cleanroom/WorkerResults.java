package com.zinevanhoof.cleanroom;

import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Writes to the database what the worker writes when it finishes a job, so API tests need no worker. */
public class WorkerResults {

	/** An id and a country column, both VARCHAR. */
	public static final String COLUMNS = """
			[{"position":0,"name":"id","type":"VARCHAR"},{"position":1,"name":"country","type":"VARCHAR"}]""";

	private final JdbcClient db;

	public WorkerResults(JdbcClient db) {
		this.db = db;
	}

	/** A finished PROFILE job: version 1 (lake snapshot 1) with an id and a country column of 2 rows. */
	public void profiled(UUID datasetId) {
		profiled(datasetId, 1, 2);
	}

	public void profiled(UUID datasetId, long snapshotId, long rows) {
		profiled(datasetId, snapshotId, rows, COLUMNS);
	}

	/** @param columns the version's columns as JSON, two of them (e.g. {@link #COLUMNS} with other names or types) */
	public void profiled(UUID datasetId, long snapshotId, long rows, String columns) {
		version(datasetId, 1, snapshotId, 0, null, rows, columns);
		db.sql("UPDATE dataset SET status = 'AWAITING_REVIEW' WHERE id = ?").param(datasetId).update();
		db.sql("UPDATE job SET status = 'DONE', progress = 100 WHERE dataset_id = ? AND status <> 'DONE'").param(datasetId).update();
	}

	/** A version that becomes the current one, with an id (VARCHAR) and a country (VARCHAR) column. */
	public void version(UUID datasetId, int number, long snapshotId, long firstRowId, @Nullable UUID actionId, long rows) {
		version(datasetId, number, snapshotId, firstRowId, actionId, rows, COLUMNS);
	}

	/**
	 * @param columns the version's columns as JSON, two of them; the first has shape {@code 9}, the second
	 *                {@code Aaaaaaa} and {@code aaaaaaa}
	 */
	public void version(UUID datasetId, int number, long snapshotId, long firstRowId, @Nullable UUID actionId, long rows,
			String columns) {
		UUID id = UUID.randomUUID();
		UUID first = UUID.randomUUID();
		UUID second = UUID.randomUUID();
		db.sql("""
				INSERT INTO dataset_version (id, dataset_id, number, action_id, snapshot_id, first_row_id, row_count, columns,
				                             created_at)
				VALUES (?, ?, ?, ?, ?, ?, ?, cast(? AS jsonb), now())""")
			.params(id, datasetId, number, actionId, snapshotId, firstRowId, rows, columns)
			.update();
		db.sql("""
				INSERT INTO column_profile (id, dataset_id, null_count, blank_count, distinct_count, shape_count)
				VALUES (?, ?, 0, 0, 2, 1), (?, ?, 0, 0, 2, 2)""")
			.params(first, datasetId, second, datasetId).update();
		db.sql("INSERT INTO dataset_version_profile (version_id, position, profile_id) VALUES (?, 0, ?), (?, 1, ?)")
			.params(id, first, id, second).update();
		db.sql("""
				INSERT INTO column_shape (profile_id, rank, shape, value_count, distinct_values, examples)
				VALUES (?, 0, '9', 2, 2, '{1,2}'), (?, 0, 'Aaaaaaa', 1, 1, '{Belgium}'), (?, 1, 'aaaaaaa', 1, 1, '{belgium}')""")
			.params(first, second, second).update();
		db.sql("UPDATE dataset SET current_version_id = ? WHERE id = ?").params(id, datasetId).update();
	}

	/** A finished SCAN job: its job is done and the scan holds its result, of the dataset's current version. */
	public void scanned(UUID scanId, String resultJson) {
		db.sql("UPDATE job SET status = 'DONE', progress = 100 WHERE scan_id = ?").param(scanId).update();
		db.sql("""
				UPDATE scan SET status = 'SCANNED', result = cast(? AS jsonb), base_version = (
				  SELECT v.number FROM dataset d JOIN dataset_version v ON v.id = d.current_version_id WHERE d.id = scan.dataset_id)
				WHERE id = ?""")
			.params(resultJson, scanId).update();
	}

	/** A finished APPLY job: the action made the given version (lake snapshot = version) with 5 changed cells. */
	public void applied(UUID datasetId, UUID actionId, int version) {
		applied(datasetId, actionId, version, COLUMNS);
	}

	/** @param columns the new version's columns as JSON, two of them */
	public void applied(UUID datasetId, UUID actionId, int version, String columns) {
		db.sql("UPDATE job SET status = 'DONE', progress = 100 WHERE action_id = ?").param(actionId).update();
		db.sql("UPDATE action SET status = 'APPLIED', result_version = ?, cells_changed = 5 WHERE id = ?")
			.params(version, actionId).update();
		version(datasetId, version, version, 0, actionId, 2, columns);
	}

}
