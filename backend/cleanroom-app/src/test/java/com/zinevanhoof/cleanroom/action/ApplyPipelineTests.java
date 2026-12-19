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
import com.zinevanhoof.cleanroom.version.ColumnShape;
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
	private static final String PLACEHOLDERS = setValue("""
			{"kind":"MATCHING","position":1,"column":"age","values":["n/a","-","999"],"blanks":true,"from":{"kind":"TYPED"}},
			{"kind":"MATCHING","position":2,"column":"country","values":["unknown","?"],"blanks":false,"from":{"kind":"TYPED"}}""",
			"{\"kind\":\"NULL\"}");

	/** Row 0 of country (position 2) of the version given with {@code formatted} gets the text "checked". */
	private static final String CHECKED_ROW_0 = setValue("""
			{"kind":"RANGE","version":%d,"rows":{"from":0,"to":0},"columns":[{"position":2,"name":"country"}]}""",
			"{\"kind\":\"TEXT\",\"text\":\"checked\"}");

	@Autowired
	WorkerTestSupport support;

	@Autowired
	JdbcClient db;

	@Test
	void chosenValuesBecomeNullInANewVersion() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		long v1 = snapshot(upload, 1);

		Started started = support.apply(upload.datasetId(), "SET_VALUE", PLACEHOLDERS);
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
		assertThat(after.get("age").getNullCount()).isEqualTo(10);
		assertThat(after.get("age").getBlankCount()).isZero();
		assertThat(support.shapes(upload.datasetId(), 2).get("age")).extracting(ColumnShape::getShape).containsExactly("99");
		assertThat(after.get("country").getNullCount()).isEqualTo(3);
		assertThat(after.get("birth_date").getId()).isEqualTo(before.get("birth_date").getId());
		assertThat(after.get("id").getId()).isEqualTo(before.get("id").getId());

		// The snapshot is tagged with the action, which is how a retry recognizes it.
		assertThat(db.sql("SELECT commit_message FROM ducklake.ducklake_snapshot_changes WHERE snapshot_id = ?")
			.param(v2).query(String.class).single()).isEqualTo("Set values");
	}

	@Test
	void chosenValuesGetATypedValueInANewVersion() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		long v1 = snapshot(upload, 1);

		Started started = support.apply(upload.datasetId(), "SET_VALUE", setValue("""
				{"kind":"MATCHING","position":1,"column":"age","values":["n/a","-","999"],"blanks":true,"from":{"kind":"TYPED"}}""",
				"""
				{"kind":"TEXT","text":"unknown"}"""));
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
		assertThat(after.get("age").getBlankCount()).isZero();
		assertThat(support.shapes(upload.datasetId(), 2).get("age")).extracting(ColumnShape::getShape).containsExactly("99", "aaaaaaa");
		assertThat(after.get("country").getId()).isEqualTo(before.get("country").getId());
	}

	@Test
	void aTypedValueIsCastToTheColumnsType(@TempDir Path dir) throws Exception {
		Path parquet = dir.resolve("readings.parquet");
		try (Connection duckdb = DriverManager.getConnection("jdbc:duckdb:"); Statement statement = duckdb.createStatement()) {
			statement.execute("COPY (SELECT range AS id, CASE WHEN range % 10 = 0 THEN -1 ELSE range * 1.5 END::DOUBLE AS reading "
					+ "FROM range(30)) TO '" + parquet + "' (FORMAT parquet)");
		}
		Upload upload = support.profiled("parquet", Files.readAllBytes(parquet));

		Started started = support.apply(upload.datasetId(), "SET_VALUE", setValue("""
				{"kind":"MATCHING","position":1,"column":"reading","values":["-1.0"],"blanks":false,"from":{"kind":"TYPED"}}""",
				"""
				{"kind":"TEXT","text":"0"}"""));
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
		Started started = support.apply(upload.datasetId(), "SET_VALUE", PLACEHOLDERS);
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
		assertThat(support.profiles(upload.datasetId(), 2).get("age").getNullCount()).isEqualTo(10);
	}

	@Test
	void anActionThatChangesNothingMakesAVersionWithTheSameData() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		support.awaitJob(support.apply(upload.datasetId(), "SET_VALUE", PLACEHOLDERS).jobId(), "DONE");
		Started again = support.apply(upload.datasetId(), "SET_VALUE", PLACEHOLDERS);
		support.awaitJob(again.jobId(), "DONE");

		assertThat(support.action(again.actionId())).containsEntry("status", "APPLIED").containsEntry("cells_changed", 0L);
		assertThat(snapshot(upload, 3)).isEqualTo(snapshot(upload, 2));
	}

	@Test
	void cellsAnApplyChangedBeforeItFailedAreNotCarriedIntoTheNextVersion() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		Started leftover = support.apply(upload.datasetId(), "SET_VALUE", PLACEHOLDERS);
		support.awaitJob(leftover.jobId(), "DONE");
		forgetVersion(upload, 2, leftover, "DRAFT");

		Started next = support.apply(upload.datasetId(), "SET_VALUE", CHECKED_ROW_0.formatted(1));
		support.awaitJob(next.jobId(), "DONE");

		// Version 2 is version 1 with only its own change: the leftover nulls were put back, and not counted.
		assertThat(support.action(next.actionId())).containsEntry("result_version", 2).containsEntry("cells_changed", 1L);
		long v1 = snapshot(upload, 1);
		long v2 = snapshot(upload, 2);
		assertThat(support.lakeColumn(upload.datasetId(), v2, "age"))
			.containsExactlyElementsOf(support.lakeColumn(upload.datasetId(), v1, "age"));
		List<String> country = support.lakeColumn(upload.datasetId(), v1, "country");
		country.set(0, "checked");
		assertThat(support.lakeColumn(upload.datasetId(), v2, "country")).containsExactlyElementsOf(country);
		assertThat(support.profiles(upload.datasetId(), 2).get("age").getId())
			.isEqualTo(support.profiles(upload.datasetId(), 1).get("age").getId());
		assertThat(support.lakeColumnByRowId(upload.datasetId(), v2, "age").keySet())
			.containsExactlyElementsOf(support.lakeColumnByRowId(upload.datasetId(), v1, "age").keySet());

		// The failed one, applied again on version 2, does not reuse its commit on version 1 but is written anew.
		db.sql("UPDATE action SET status = 'APPLYING', base_version = 2, message = NULL WHERE id = ?")
			.param(leftover.actionId()).update();
		requeue(leftover);
		support.awaitJob(leftover.jobId(), "DONE");
		assertThat(support.action(leftover.actionId())).containsEntry("result_version", 3).containsEntry("cells_changed", 12L);
		assertThat(support.profiles(upload.datasetId(), 3).get("age").getNullCount()).isEqualTo(10);
		assertThat(support.lakeColumn(upload.datasetId(), snapshot(upload, 3), "country").getFirst()).isEqualTo("checked");
	}

	@Test
	void rowsAFailedRestoreRewroteStopTheNextActionUntilARestoreWritesThemAgain() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		support.awaitJob(support.apply(upload.datasetId(), "SET_VALUE", PLACEHOLDERS).jobId(), "DONE");
		Started leftover = support.apply(upload.datasetId(), "RESTORE", "{\"type\":\"RESTORE\",\"targetVersion\":1}");
		support.awaitJob(leftover.jobId(), "DONE");
		forgetVersion(upload, 3, leftover, "FAILED");

		Started next = support.apply(upload.datasetId(), "SET_VALUE", CHECKED_ROW_0.formatted(2));
		support.awaitJob(next.jobId(), "FAILED");
		assertThat(support.action(next.actionId())).containsEntry("status", "DRAFT");
		assertThat((String) support.action(next.actionId()).get("message")).contains("Restore an older version and then version 2");
		assertThat(support.versions(upload.datasetId())).hasSize(2);

		support.awaitJob(support.apply(upload.datasetId(), "RESTORE", "{\"type\":\"RESTORE\",\"targetVersion\":1}").jobId(), "DONE");
		support.awaitJob(support.apply(upload.datasetId(), "RESTORE", "{\"type\":\"RESTORE\",\"targetVersion\":2}").jobId(), "DONE");
		Started again = support.apply(upload.datasetId(), "SET_VALUE", CHECKED_ROW_0.formatted(4));
		support.awaitJob(again.jobId(), "DONE");
		assertThat(support.action(again.actionId())).containsEntry("result_version", 5).containsEntry("cells_changed", 1L);
		assertThat(support.profiles(upload.datasetId(), 5).get("age").getNullCount()).isEqualTo(10);
	}

	/**
	 * As if the action's apply failed after its commit: the dataset goes back to the version before, the version is
	 * gone and the action is {@code status} (a SET_VALUE is a draft again, a RESTORE FAILED); its snapshot stays.
	 */
	private void forgetVersion(Upload upload, int version, Started started, String status) {
		db.sql("""
				UPDATE dataset d SET current_version_id = v.id FROM dataset_version v
				WHERE v.dataset_id = d.id AND v.number = ? AND d.id = ?""").params(version - 1, upload.datasetId()).update();
		db.sql("DELETE FROM dataset_version WHERE dataset_id = ? AND number = ?").params(upload.datasetId(), version).update();
		db.sql("""
				UPDATE action SET status = ?, base_version = CASE WHEN ? = 'DRAFT' THEN NULL ELSE base_version END,
					result_version = NULL, cells_changed = NULL, message = 'failed' WHERE id = ?""")
			.params(status, status, started.actionId()).update();
		db.sql("UPDATE job SET status = 'FAILED', claimed_by = NULL WHERE id = ?").param(started.jobId()).update();
	}

	private void requeue(Started started) {
		db.sql("UPDATE job SET status = 'QUEUED', claimed_by = NULL WHERE id = ?").param(started.jobId()).update();
	}

	@Test
	void restoringAnOlderVersionMakesANewVersionWithItsData() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		Started nulls = support.apply(upload.datasetId(), "SET_VALUE", PLACEHOLDERS);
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
		assertThat(support.profiles(upload.datasetId(), 3).values()).extracting(ColumnProfile::getId)
			.containsExactlyElementsOf(support.profiles(upload.datasetId(), 1).values().stream().map(ColumnProfile::getId).toList());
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
		Started nulls = support.apply(upload.datasetId(), "SET_VALUE", setValue("""
				{"kind":"MATCHING","position":1,"column":"code","values":["n/a"],"blanks":false,"from":{"kind":"TYPED"}}""",
				"{\"kind\":\"NULL\"}"));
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

		Started started = support.apply(upload.datasetId(), "SET_VALUE", setValue("""
				{"kind":"MATCHING","position":1,"column":"reading","values":["-1.0"],"blanks":true,"from":{"kind":"TYPED"}}""",
				"{\"kind\":\"NULL\"}"));
		support.awaitJob(started.jobId(), "DONE");

		assertThat(support.action(started.actionId())).containsEntry("cells_changed", 3L);
		ColumnProfile reading = support.profiles(upload.datasetId(), 2).get("reading");
		assertThat(support.types(upload.datasetId(), 2).get("reading")).isEqualTo("DOUBLE");
		assertThat(reading.getNullCount()).isEqualTo(3);
	}

	@Test
	void aFailedActionBecomesADraftAgainAndTheDatasetStaysUsable() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));

		Started started = support.apply(upload.datasetId(), "SET_VALUE", setValue("""
				{"kind":"MATCHING","position":99,"column":"x","values":["x"],"blanks":false,"from":{"kind":"TYPED"}}""",
				"{\"kind\":\"NULL\"}"));
		support.awaitJob(started.jobId(), "FAILED");

		assertThat(support.action(started.actionId())).containsEntry("status", "DRAFT").containsEntry("base_version", null);
		assertThat((String) support.action(started.actionId()).get("message")).contains("position 99");
		assertThat(support.dataset(upload.datasetId())).containsEntry("status", "AWAITING_REVIEW").containsEntry("current_version", 1);
		assertThat(support.versions(upload.datasetId())).hasSize(1);
	}

	@Test
	void valuesRangesAndWholeRowsGetTheValueAndCellsThatHaveItAlreadyAreNotCounted() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));

		// age n/a (rows 17, 24, 31), country of rows 1 to 4 (Belgium, ?, unknown, unknown) and all of row 40.
		Started started = support.apply(upload.datasetId(), "SET_VALUE", setValue("""
				{"kind":"MATCHING","position":1,"column":"age","values":["n/a"],"blanks":false,"from":{"kind":"GRID"}},
				{"kind":"RANGE","version":1,"rows":{"from":0,"to":3},"columns":[{"position":2,"name":"country"}]},
				{"kind":"RANGE","version":1,"rows":{"from":39,"to":39},"columns":null}""", """
				{"kind":"TEXT","text":"unknown"}"""));
		support.awaitJob(started.jobId(), "DONE");

		// Rows 3 and 4 already said unknown.
		assertThat(support.action(started.actionId())).containsEntry("cells_changed", 3L + 2 + 4);
		long v2 = snapshot(upload, 2);
		List<String> country = support.lakeColumn(upload.datasetId(), v2, "country");
		assertThat(country.subList(0, 5)).containsExactly("unknown", "unknown", "unknown", "unknown", "France");
		List<String> age = support.lakeColumn(upload.datasetId(), v2, "age");
		assertThat(age.get(16)).isEqualTo("unknown");
		assertThat(age.get(23)).isEqualTo("unknown");
		assertThat(age).doesNotContain("n/a");
		assertThat(support.lakeColumn(upload.datasetId(), v2, "id").get(39)).isEqualTo("unknown");
		assertThat(support.lakeColumn(upload.datasetId(), v2, "birth_date").get(39)).isEqualTo("unknown");
		assertThat(support.lakeColumn(upload.datasetId(), v2, "birth_date").get(37)).isEqualTo("N/A");
	}

	@Test
	void blankTextIsSetAndWholeColumnsAreSelected() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));

		Started started = support.apply(upload.datasetId(), "SET_VALUE", setValue("""
				{"kind":"RANGE","version":null,"rows":null,"columns":[{"position":3,"name":"birth_date"}]}""",
				"{\"kind\":\"BLANK\"}"));
		support.awaitJob(started.jobId(), "DONE");

		assertThat(support.action(started.actionId())).containsEntry("cells_changed", 40L);
		assertThat(support.lakeColumn(upload.datasetId(), snapshot(upload, 2), "birth_date")).containsOnly("");
		assertThat(support.profiles(upload.datasetId(), 2).get("birth_date").getBlankCount()).isEqualTo(40);
	}

	@Test
	void aQueuedActionMovesOnToTheVersionAnEarlierOneMadeUnlessItIsBoundToItsVersion() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));

		// All three were applied to version 1; they run one after the other.
		Started first = support.apply(upload.datasetId(), "SET_VALUE", PLACEHOLDERS);
		Started typed = support.applyOn(upload.datasetId(), 1, "SET_VALUE", setValue("""
				{"kind":"MATCHING","position":2,"column":"country","values":["France"],"blanks":false,"from":{"kind":"TYPED"}}""",
				"""
				{"kind":"TEXT","text":"FR"}"""));
		Started rows = support.applyOn(upload.datasetId(), 1, "SET_VALUE", setValue("""
				{"kind":"RANGE","version":1,"rows":{"from":0,"to":0},"columns":null}""", "{\"kind\":\"NULL\"}"));
		support.awaitJob(first.jobId(), "DONE");
		support.awaitJob(typed.jobId(), "DONE");
		support.awaitJob(rows.jobId(), "FAILED");

		// Typed values follow the data: applied to version 2, keeping the first action's NULLs.
		assertThat(support.action(typed.actionId())).containsEntry("base_version", 2).containsEntry("result_version", 3);
		long v3 = snapshot(upload, 3);
		assertThat(Collections.frequency(support.lakeColumn(upload.datasetId(), v3, "country"), "FR")).isEqualTo(10);
		assertThat(Collections.frequency(support.lakeColumn(upload.datasetId(), v3, "age"), null)).isEqualTo(10);
		// Rows were picked on version 1.
		assertThat(support.action(rows.actionId())).containsEntry("status", "DRAFT");
		assertThat((String) support.action(rows.actionId()).get("message")).contains("was made while this waited");
		assertThat(support.versions(upload.datasetId())).hasSize(3);
	}

	/** SET_VALUE params with these parts (JSON objects, comma-separated) and this value (JSON). */
	private static String setValue(String parts, String value) {
		return "{\"type\":\"SET_VALUE\",\"parts\":[" + parts + "],\"newValue\":" + value + "}";
	}

	private long snapshot(Upload upload, int version) {
		return db.sql("SELECT snapshot_id FROM dataset_version WHERE dataset_id = ? AND number = ?")
			.params(upload.datasetId(), version).query(Long.class).single();
	}

}
