package com.zinevanhoof.cleanroom.action;

import static com.zinevanhoof.cleanroom.WorkerTestSupport.TIMEOUT;
import static com.zinevanhoof.cleanroom.WorkerTestSupport.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.WorkerTestSupport;
import com.zinevanhoof.cleanroom.WorkerTestSupport.Started;
import com.zinevanhoof.cleanroom.WorkerTestSupport.Upload;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import com.zinevanhoof.cleanroom.version.ColumnProfile.Shape;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** APPLY jobs on real infrastructure: each action is one DuckLake snapshot and the dataset's next version. */
@SpringBootTest(properties = "cleanroom.worker.enabled=true")
@Import(TestcontainersConfiguration.class)
class ApplyPipelineTests {

	/** age (position 1): 3 × n/a, 2 × -, 2 × 999 and 2 blanks; country (position 2): 2 × unknown and 1 × ?. */
	private static final String PLACEHOLDERS = """
			{"type":"SET_NULL","selection":{"columns":[{"position":1,"values":["n/a","-","999"],"blanks":true},
			            {"position":2,"values":["unknown","?"],"blanks":false}]}}""";

	@Autowired
	WorkerTestSupport support;

	@Autowired
	JdbcClient db;

	@Test
	void chosenValuesBecomeNullInANewVersion() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		long v1 = snapshot(upload, 1);

		Started started = support.apply(upload.datasetId(), "SET_NULL", PLACEHOLDERS);
		support.awaitJob(started.jobId(), "DONE");

		assertThat(support.action(started.actionId())).containsEntry("status", "APPLIED")
			.containsEntry("result_version", 2).containsEntry("cells_changed", 12L);
		long v2 = snapshot(upload, 2);
		assertThat(v2).isGreaterThan(v1);
		assertThat(support.versions(upload.datasetId()).get(1)).containsEntry("action_id", started.actionId())
			.containsEntry("row_count", 40L);
		assertThat(support.dataset(upload.datasetId())).containsEntry("current_version", 2).containsEntry("snapshot_id", v2);

		// The new snapshot has the NULLs; the old one is untouched.
		List<String> ageV2 = support.lakeColumn(upload.datasetId(), v2, "age");
		assertThat(Collections.frequency(ageV2, null)).isEqualTo(10);
		assertThat(ageV2).doesNotContain("n/a", "-", "999", "   ");
		assertThat(support.lakeColumn(upload.datasetId(), v1, "age")).contains("n/a", "-", "999", "   ");
		assertThat(Collections.frequency(support.lakeColumn(upload.datasetId(), v2, "country"), null)).isEqualTo(3);

		// The changed columns were profiled again; the others were copied from version 1.
		Map<String, ColumnProfile> before = support.profiles(upload.datasetId(), 1);
		Map<String, ColumnProfile> after = support.profiles(upload.datasetId(), 2);
		assertThat(after.keySet()).containsExactly("id", "age", "country", "birth_date");
		assertThat(after.get("age").nullCount()).isEqualTo(10);
		assertThat(after.get("age").blankCount()).isZero();
		assertThat(after.get("age").shapes()).extracting(Shape::shape).containsExactly("99");
		assertThat(after.get("country").nullCount()).isEqualTo(3);
		assertThat(after.get("birth_date")).isEqualTo(before.get("birth_date"));
		assertThat(after.get("id")).isEqualTo(before.get("id"));

		// The snapshot is tagged with the action, which is how a retry recognizes it.
		assertThat(db.sql("SELECT commit_message FROM ducklake.ducklake_snapshot_changes WHERE snapshot_id = ?")
			.param(v2).query(String.class).single()).isEqualTo("Set values to NULL");
	}

	@Test
	void chosenValuesAreReplacedInANewVersion() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		long v1 = snapshot(upload, 1);

		Started started = support.apply(upload.datasetId(), "REPLACE", """
				{"type":"REPLACE","selection":{"columns":[{"position":1,"values":["n/a","-","999"],"blanks":true}]},
				 "replacement":"unknown"}""");
		support.awaitJob(started.jobId(), "DONE");

		assertThat(support.action(started.actionId())).containsEntry("status", "APPLIED")
			.containsEntry("result_version", 2).containsEntry("cells_changed", 9L);
		long v2 = snapshot(upload, 2);
		List<String> ageV2 = support.lakeColumn(upload.datasetId(), v2, "age");
		assertThat(Collections.frequency(ageV2, "unknown")).isEqualTo(9);
		assertThat(ageV2).doesNotContain("n/a", "-", "999", "   ");
		// The one empty cell stays empty: only the chosen values were replaced.
		assertThat(Collections.frequency(ageV2, null)).isEqualTo(1);
		assertThat(support.lakeColumn(upload.datasetId(), v1, "age")).contains("n/a", "-", "999", "   ");

		Map<String, ColumnProfile> before = support.profiles(upload.datasetId(), 1);
		Map<String, ColumnProfile> after = support.profiles(upload.datasetId(), 2);
		assertThat(after.get("age").blankCount()).isZero();
		assertThat(after.get("age").shapes()).extracting(Shape::shape).containsExactly("99", "aaaaaaa");
		assertThat(after.get("country")).isEqualTo(before.get("country"));
		assertThat(db.sql("SELECT commit_message FROM ducklake.ducklake_snapshot_changes WHERE snapshot_id = ?")
			.param(v2).query(String.class).single()).isEqualTo("Replace values");
	}

	@Test
	void aReplacementIsCastToTheColumnsType(@TempDir Path dir) throws Exception {
		Path parquet = dir.resolve("readings.parquet");
		try (Connection duckdb = DriverManager.getConnection("jdbc:duckdb:"); Statement statement = duckdb.createStatement()) {
			statement.execute("COPY (SELECT range AS id, CASE WHEN range % 10 = 0 THEN -1 ELSE range * 1.5 END::DOUBLE AS reading "
					+ "FROM range(30)) TO '" + parquet + "' (FORMAT parquet)");
		}
		Upload upload = support.profiled("parquet", Files.readAllBytes(parquet));

		Started started = support.apply(upload.datasetId(), "REPLACE", """
				{"type":"REPLACE","selection":{"columns":[{"position":1,"values":["-1.0"],"blanks":false}]},"replacement":"0"}""");
		support.awaitJob(started.jobId(), "DONE");

		assertThat(support.action(started.actionId())).containsEntry("cells_changed", 3L);
		assertThat(support.types(upload.datasetId(), 2).get("reading")).isEqualTo("DOUBLE");
		List<String> readings = support.lakeColumn(upload.datasetId(), snapshot(upload, 2), "reading");
		assertThat(Collections.frequency(readings, "0.0")).isEqualTo(3);
		assertThat(readings).doesNotContain("-1.0");
	}

	@Test
	void retriedApplyReusesTheSnapshotItAlreadyCommitted() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		Started started = support.apply(upload.datasetId(), "SET_NULL", PLACEHOLDERS);
		support.awaitJob(started.jobId(), "DONE");
		long v2 = snapshot(upload, 2);
		long snapshots = db.sql("SELECT count(*) FROM ducklake.ducklake_snapshot").query(Long.class).single();

		// As if the worker crashed after committing to the lake but before writing the version, and the reaper requeued.
		db.sql("""
				UPDATE dataset d SET current_version_id = v.id FROM dataset_version v
				WHERE v.dataset_id = d.id AND v.number = 1 AND d.id = ?""").param(upload.datasetId()).update();
		db.sql("DELETE FROM dataset_version WHERE dataset_id = ? AND number = 2").param(upload.datasetId()).update();
		db.sql("UPDATE action SET status = 'APPLYING', result_version = NULL, cells_changed = NULL WHERE id = ?")
			.param(started.actionId()).update();
		db.sql("UPDATE job SET status = 'QUEUED', claimed_by = NULL WHERE id = ?").param(started.jobId()).update();

		await().atMost(TIMEOUT).until(() -> "DONE".equals(support.job(started.jobId()).get("status"))
				&& (int) support.job(started.jobId()).get("attempts") == 2);
		assertThat(snapshot(upload, 2)).isEqualTo(v2);
		assertThat(db.sql("SELECT count(*) FROM ducklake.ducklake_snapshot").query(Long.class).single()).isEqualTo(snapshots);
		assertThat(support.action(started.actionId())).containsEntry("status", "APPLIED").containsEntry("cells_changed", 12L);
		assertThat(support.profiles(upload.datasetId(), 2).get("age").nullCount()).isEqualTo(10);
	}

	@Test
	void restoringAnOlderVersionMakesANewVersionWithItsData() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		Started nulls = support.apply(upload.datasetId(), "SET_NULL", PLACEHOLDERS);
		support.awaitJob(nulls.jobId(), "DONE");

		Started restore = support.apply(upload.datasetId(), "RESTORE", "{\"type\":\"RESTORE\",\"targetVersion\":1}");
		support.awaitJob(restore.jobId(), "DONE");

		assertThat(support.action(restore.actionId())).containsEntry("status", "APPLIED").containsEntry("result_version", 3)
			.containsEntry("cells_changed", 40L);
		assertThat(support.dataset(upload.datasetId())).containsEntry("current_version", 3);
		long v3 = snapshot(upload, 3);
		assertThat(support.lakeColumn(upload.datasetId(), v3, "age"))
			.containsExactlyElementsOf(support.lakeColumn(upload.datasetId(), snapshot(upload, 1), "age"));
		// Version 2 is still there to go back to.
		assertThat(Collections.frequency(support.lakeColumn(upload.datasetId(), snapshot(upload, 2), "age"), null)).isEqualTo(10);
		assertThat(support.profiles(upload.datasetId(), 3).values())
			.containsExactlyElementsOf(support.profiles(upload.datasetId(), 1).values());
	}

	@Test
	void everyVersionsRowsHaveConsecutiveRowIdsFromItsFirstRowId(@TempDir Path dir) throws Exception {
		// Several row groups, so the lake writes run in parallel.
		int rows = 300_000;
		Path parquet = dir.resolve("many.parquet");
		try (Connection duckdb = DriverManager.getConnection("jdbc:duckdb:"); Statement statement = duckdb.createStatement()) {
			statement.execute("COPY (SELECT range AS id, CASE WHEN range % 7 = 0 THEN 'n/a' ELSE 'x' || range END AS code "
					+ "FROM range(" + rows + ")) TO '" + parquet + "' (FORMAT parquet)");
		}
		Upload upload = support.profiled("parquet", Files.readAllBytes(parquet));
		Started nulls = support.apply(upload.datasetId(), "SET_NULL", """
				{"type":"SET_NULL","selection":{"columns":[{"position":1,"values":["n/a"],"blanks":false}]}}""");
		support.awaitJob(nulls.jobId(), "DONE");
		Started restore = support.apply(upload.datasetId(), "RESTORE", "{\"type\":\"RESTORE\",\"targetVersion\":1}");
		support.awaitJob(restore.jobId(), "DONE");

		List<Map<String, Object>> versions = support.versions(upload.datasetId());
		assertThat(versions).hasSize(3);
		for (Map<String, Object> version : versions) {
			long first = (long) version.get("first_row_id");
			Map<Long, String> ids = support.lakeColumnByRowId(upload.datasetId(), (long) version.get("snapshot_id"), "id");
			// Row n is rowid first + n, and the rows keep their order.
			assertThat(ids).hasSize(rows);
			long n = 0;
			for (Map.Entry<Long, String> row : ids.entrySet()) {
				assertThat(row.getKey()).isEqualTo(first + n);
				assertThat(row.getValue()).isEqualTo(String.valueOf(n));
				n++;
			}
		}
		// Updating keeps the rowids; restoring rewrites the table, so its rows get new ones.
		assertThat(versions.get(1).get("first_row_id")).isEqualTo(versions.get(0).get("first_row_id"));
		assertThat((long) versions.get(2).get("first_row_id")).isGreaterThanOrEqualTo((long) versions.get(0).get("first_row_id") + rows);
	}

	@Test
	void typedColumnsMatchOnTheirStringForm(@TempDir Path dir) throws Exception {
		Path parquet = dir.resolve("readings.parquet");
		try (Connection duckdb = DriverManager.getConnection("jdbc:duckdb:"); Statement statement = duckdb.createStatement()) {
			statement.execute("COPY (SELECT range AS id, CASE WHEN range % 10 = 0 THEN -1 ELSE range * 1.5 END::DOUBLE AS reading "
					+ "FROM range(30)) TO '" + parquet + "' (FORMAT parquet)");
		}
		Upload upload = support.profiled("parquet", Files.readAllBytes(parquet));
		assertThat(support.types(upload.datasetId(), 1).get("reading")).isEqualTo("DOUBLE");

		Started started = support.apply(upload.datasetId(), "SET_NULL", """
				{"type":"SET_NULL","selection":{"columns":[{"position":1,"values":["-1.0"],"blanks":true}]}}""");
		support.awaitJob(started.jobId(), "DONE");

		assertThat(support.action(started.actionId())).containsEntry("cells_changed", 3L);
		ColumnProfile reading = support.profiles(upload.datasetId(), 2).get("reading");
		assertThat(support.types(upload.datasetId(), 2).get("reading")).isEqualTo("DOUBLE");
		assertThat(reading.nullCount()).isEqualTo(3);
	}

	@Test
	void aFailedActionFailsTheActionButNotTheDataset() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));

		Started started = support.apply(upload.datasetId(), "SET_NULL", """
				{"type":"SET_NULL","selection":{"columns":[{"position":99,"values":["x"],"blanks":false}]}}""");
		support.awaitJob(started.jobId(), "FAILED");

		assertThat(support.action(started.actionId())).containsEntry("status", "FAILED");
		assertThat((String) support.action(started.actionId()).get("message")).contains("position 99");
		assertThat(support.dataset(upload.datasetId())).containsEntry("status", "AWAITING_REVIEW").containsEntry("current_version", 1);
		assertThat(support.versions(upload.datasetId())).hasSize(1);
	}

	private long snapshot(Upload upload, int version) {
		return db.sql("SELECT snapshot_id FROM dataset_version WHERE dataset_id = ? AND number = ?")
			.params(upload.datasetId(), version).query(Long.class).single();
	}

}
