package com.zinevanhoof.cleanroom;

import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Writes to the database what the worker writes when it finishes a job, so API tests need no worker. */
public class WorkerResults {

	/** An id and a country column, both VARCHAR. */
	public static final String COLUMNS = """
			[{"position":0,"name":"id","type":"VARCHAR"},{"position":1,"name":"country","type":"VARCHAR"}]""";

	private static final String PROFILES = """
			[{"position":0,"nullCount":0,"blankCount":0,"distinctCount":2,"sampleValues":["1","2"],
			  "shapes":[{"shape":"9","count":2,"distinctValues":2,"examples":["1","2"]}],"shapeCount":1,"valueClusters":[]},
			 {"position":1,"nullCount":0,"blankCount":0,"distinctCount":2,"sampleValues":["Belgium","belgium"],
			  "shapes":[{"shape":"Aaaaaaa","count":1,"distinctValues":1,"examples":["Belgium"]}],"shapeCount":2,
			  "valueClusters":[{"canonical":"Belgium","totalCount":2,"variants":[
			    {"value":"Belgium","count":1,"similarity":1.0},{"value":"belgium","count":1,"similarity":1.0}]}]}]""";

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

	/** A version that becomes the current one, with an id (VARCHAR) and a country (VARCHAR, with spelling variants) column. */
	public void version(UUID datasetId, int number, long snapshotId, long firstRowId, @Nullable UUID actionId, long rows) {
		version(datasetId, number, snapshotId, firstRowId, actionId, rows, COLUMNS);
	}

	/** @param columns the version's columns as JSON, two of them */
	public void version(UUID datasetId, int number, long snapshotId, long firstRowId, @Nullable UUID actionId, long rows,
			String columns) {
		UUID id = UUID.randomUUID();
		db.sql("""
				INSERT INTO dataset_version (id, dataset_id, number, action_id, snapshot_id, first_row_id, row_count, columns,
				                             profiles, created_at)
				VALUES (?, ?, ?, ?, ?, ?, ?, cast(? AS jsonb), cast(? AS jsonb), now())""")
			.params(id, datasetId, number, actionId, snapshotId, firstRowId, rows, columns, PROFILES).update();
		db.sql("UPDATE dataset SET current_version_id = ? WHERE id = ?").params(id, datasetId).update();
	}

	/** A finished SCAN job: the dataset's latest job is done and the scan holds its result. */
	public void scanned(UUID scanId, String resultJson) {
		db.sql("UPDATE job SET status = 'DONE', progress = 100 WHERE scan_id = ?").param(scanId).update();
		db.sql("UPDATE scan SET status = 'SCANNED', result = cast(? AS jsonb) WHERE id = ?")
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
