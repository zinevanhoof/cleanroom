package com.zinevanhoof.cleanroom.action;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.zinevanhoof.cleanroom.Browser;
import com.zinevanhoof.cleanroom.KratosTestSupport;
import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.WorkerResults;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Actions and versions through the API: starting an action (with or without the scan its selection came from),
 * restoring a version, and the rules around them (owner scoping, a ready dataset, one active job, checked params, a
 * scan that still fits). Worker results are written to the database directly (the worker is off, so queued jobs stay
 * QUEUED).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ActionTests {

	private static final byte[] CSV = "id,country\n1,Belgium\n2,n/a\n".getBytes(StandardCharsets.UTF_8);

	private static final String SCAN_RESULT = """
			{"type":"DISGUISED_NULLS","aiAvailable":true,"aiMessage":null,"detectorAvailable":true,"columns":[{"position":1,"name":"country",
			 "dataType":"VARCHAR","blankCount":0,"candidates":[{"value":"n/a","count":1,"shape":"a/a","verdict":"NULL",
			 "reason":"placeholder","detectorScore":6.5}]}]}""";

	/** id is a number, so a replacement there must cast to BIGINT. */
	private static final String TYPED_COLUMNS = """
			[{"position":0,"name":"id","type":"BIGINT"},{"position":1,"name":"country","type":"VARCHAR"}]""";

	/** Column 1 renamed, as a later action might do. */
	private static final String RENAMED_COLUMNS = """
			[{"position":0,"name":"id","type":"VARCHAR"},{"position":1,"name":"land","type":"VARCHAR"}]""";

	private static final List<Map<String, Object>> NA = List.of(column(1, List.of("n/a"), false));

	@Autowired
	MockMvcTester mvc;

	@Autowired
	KratosTestSupport kratos;

	@Autowired
	JsonMapper json;

	@Autowired
	JdbcClient db;

	@Test
	void setNullIsAppliedRightAway() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);

		MvcTestResult started = user.post(actions(datasetId), setNull(NA));

		assertThat(started).hasStatus(HttpStatus.CREATED).bodyJson()
			.hasPathSatisfying("$.type", type -> type.assertThat().isEqualTo("SET_NULL"))
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("APPLYING"))
			.hasPathSatisfying("$.baseVersion", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.scanId", scan -> scan.assertThat().isNull())
			.hasPathSatisfying("$.params.type", type -> type.assertThat().isEqualTo("SET_NULL"))
			.hasPathSatisfying("$.params.selection.columns[0].values[0]", value -> value.assertThat().isEqualTo("n/a"));
		UUID actionId = id(started);
		Map<String, Object> job = db.sql("SELECT * FROM job WHERE action_id = ?").param(actionId).query().singleRow();
		assertThat(job).containsEntry("type", "APPLY").containsEntry("status", "QUEUED").containsEntry("dataset_id", datasetId);
		// Stored with its type, so the APPLY job reads it back as SET_NULL params.
		String params = db.sql("SELECT params::text FROM action WHERE id = ?").param(actionId).query(String.class).single();
		assertThat(json.readTree(params).get("type").asString()).isEqualTo("SET_NULL");

		assertThat(user.get("/api/datasets/" + datasetId)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.phase", phase -> phase.assertThat().isEqualTo("WORKING"))
			.hasPathSatisfying("$.job.type", type -> type.assertThat().isEqualTo("APPLY"))
			.hasPathSatisfying("$.job.actionId", id -> id.assertThat().isEqualTo(actionId.toString()));
		assertThat(user.get(actions(datasetId) + "/" + actionId)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("APPLYING"));
	}

	@Test
	void replaceIsAppliedRightAwayWithItsReplacement() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);

		MvcTestResult started = user.post(actions(datasetId), replace(NA, "unknown"));

		assertThat(started).hasStatus(HttpStatus.CREATED).bodyJson()
			.hasPathSatisfying("$.type", type -> type.assertThat().isEqualTo("REPLACE"))
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("APPLYING"))
			.hasPathSatisfying("$.params.type", type -> type.assertThat().isEqualTo("REPLACE"))
			.hasPathSatisfying("$.params.replacement", value -> value.assertThat().isEqualTo("unknown"))
			.hasPathSatisfying("$.params.selection.columns[0].position", position -> position.assertThat().isEqualTo(1));
		assertThat(db.sql("SELECT type FROM job WHERE action_id = ?").param(id(started)).query(String.class).single())
			.isEqualTo("APPLY");
	}

	@Test
	void theParamsAreChecked() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		String start = actions(datasetId);

		assertThat(user.post(start, Map.of("type", "SET_NULL"))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(start, Map.of("type", "SET_NULL", "params", Map.of("type", "SET_NULL")))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(start, Map.of("type", "SET_NULL", "params", Map.of("type", "RESTORE", "targetVersion", 1))))
			.hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(start, setNull(List.of()))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(start, setNull(List.of(column(7, List.of("x"), false))))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(start, setNull(List.of(column(1, List.of("x"), false), column(1, List.of("y"), false)))))
			.hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(start, setNull(List.of(column(1, List.of(), false)))))
			.hasStatus(HttpStatus.BAD_REQUEST).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("invalid_request"));
		assertThat(user.post(start, setNull(List.of(column(1, List.of("x".repeat(1001)), false))))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(start, replace(NA, ""))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(start, Map.of("type", "REPLACE", "params", Map.of("type", "REPLACE", "selection", Map.of("columns", NA)))))
			.hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(start, replace(NA, " n/a ")))
			.hasStatus(HttpStatus.BAD_REQUEST).bodyJson()
			.hasPathSatisfying("$.message", message -> message.assertThat().asString().contains("both replaced and the replacement"));
		assertThat(db.sql("SELECT count(*) FROM action WHERE dataset_id = ?").param(datasetId).query(Long.class).single()).isZero();

		// Values the user typed themselves are fine, and so are blanks only.
		assertThat(user.post(start, setNull(List.of(column(1, List.of("N.V.T."), true))))).hasStatus(HttpStatus.CREATED);
	}

	@Test
	void aReplacementMustCastToTheColumnsType() throws Exception {
		Browser user = browser();
		UUID datasetId = user.uploadAndConfirm("customers.csv", CSV);
		new WorkerResults(db).profiled(datasetId, 1, 2, TYPED_COLUMNS);
		String start = actions(datasetId);
		List<Map<String, Object>> minusOne = List.of(column(0, List.of("-1"), false));

		assertThat(user.post(start, replace(minusOne, "unknown")))
			.hasStatus(HttpStatus.BAD_REQUEST).bodyJson()
			.hasPathSatisfying("$.message", message -> message.assertThat().asString().contains("not a valid BIGINT for column id"));

		assertThat(user.post(start, replace(minusOne, "0"))).hasStatus(HttpStatus.CREATED);
	}

	@Test
	void anActionCanUseAScanOfAnOlderVersionWhileItsColumnsAreTheSame() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID scanId = scanned(user, datasetId, List.of(1));

		MvcTestResult first = user.post(actions(datasetId), withScan(setNull(NA), scanId));
		assertThat(first).hasStatus(HttpStatus.CREATED).bodyJson()
			.hasPathSatisfying("$.scanId", scan -> scan.assertThat().isEqualTo(scanId.toString()));
		new WorkerResults(db).applied(datasetId, id(first), 2);

		// The scan looked at version 1; version 2 has the same columns, so its values still mean the same cells.
		MvcTestResult second = user.post(actions(datasetId), withScan(replace(List.of(column(1, List.of("Belgium"), false)), "BE"), scanId));
		assertThat(second).hasStatus(HttpStatus.CREATED).bodyJson()
			.hasPathSatisfying("$.baseVersion", version -> version.assertThat().isEqualTo(2))
			.hasPathSatisfying("$.scanId", scan -> scan.assertThat().isEqualTo(scanId.toString()));
		assertThat(db.sql("SELECT status FROM scan WHERE id = ?").param(scanId).query(String.class).single()).isEqualTo("SCANNED");
		new WorkerResults(db).applied(datasetId, id(second), 3);

		assertThat(user.get("/api/datasets/" + datasetId + "/versions")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$[0].action.type", type -> type.assertThat().isEqualTo("REPLACE"))
			.hasPathSatisfying("$[0].action.scan", scan -> scan.assertThat().isEqualTo("DISGUISED_NULLS"))
			.hasPathSatisfying("$[0].action.replacement", replacement -> replacement.assertThat().isEqualTo("BE"))
			.hasPathSatisfying("$[0].action.columnsChanged", columns -> columns.assertThat().isEqualTo(1))
			.hasPathSatisfying("$[1].action.type", type -> type.assertThat().isEqualTo("SET_NULL"))
			.hasPathSatisfying("$[1].action.scan", scan -> scan.assertThat().isEqualTo("DISGUISED_NULLS"))
			.hasPathSatisfying("$[1].action.replacement", replacement -> replacement.assertThat().isNull());
	}

	@Test
	void aScanCanNoLongerBeUsedOnceItsColumnsChanged() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID scanId = scanned(user, datasetId, null);
		// Meanwhile another action made version 2, in which column 1 has another name.
		UUID other = id(user.post(actions(datasetId), setNull(List.of(column(0, List.of("9"), false)))));
		new WorkerResults(db).applied(datasetId, other, 2, RENAMED_COLUMNS);

		assertThat(user.post(actions(datasetId), withScan(setNull(NA), scanId)))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("stale_scan"))
			.hasPathSatisfying("$.message", message -> message.assertThat().asString().contains("country"));
		// Column 0 did not change, so values in it can still come from the scan.
		assertThat(user.post(actions(datasetId), withScan(setNull(List.of(column(0, List.of("1"), false))), scanId)))
			.hasStatus(HttpStatus.CREATED);
	}

	@Test
	void theScanMustBeFinishedAndHaveLookedAtTheColumns() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID scanId = scanned(user, datasetId, List.of(1));

		UUID otherDataset = ready(user);
		new WorkerResults(db).applied(datasetId, id(user.post(actions(datasetId), setNull(NA))), 2);

		assertThat(user.post(actions(datasetId), withScan(setNull(List.of(column(0, List.of("1"), false))), scanId)))
			.hasStatus(HttpStatus.BAD_REQUEST).bodyJson()
			.hasPathSatisfying("$.message", message -> message.assertThat().asString().contains("not part of this scan"));
		// A restore works on a version, not on a selection.
		assertThat(user.post(actions(datasetId), withScan(Map.of("type", "RESTORE", "params", Map.of("type", "RESTORE", "targetVersion", 1)), scanId)))
			.hasStatus(HttpStatus.BAD_REQUEST).bodyJson()
			.hasPathSatisfying("$.message", message -> message.assertThat().asString().contains("does not use a scan"));
		assertThat(user.post(actions(datasetId), withScan(setNull(NA), UUID.randomUUID()))).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(user.post(actions(otherDataset), withScan(setNull(NA), scanId))).hasStatus(HttpStatus.NOT_FOUND);

		user.post("/api/datasets/" + datasetId + "/scans/" + scanId + "/discard", Map.of());
		assertThat(user.post(actions(datasetId), withScan(setNull(NA), scanId)))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("scan_not_ready"));
	}

	@Test
	void anActionCanOnlyRunOnAReadyDatasetWithoutAnotherJob() throws Exception {
		Browser user = browser();
		UUID uploaded = user.uploadAndConfirm("customers.csv", CSV);
		assertThat(user.post(actions(uploaded), setNull(NA)))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("dataset_not_ready"));
		new WorkerResults(db).profiled(uploaded);

		assertThat(user.post(actions(uploaded), setNull(NA))).hasStatus(HttpStatus.CREATED);
		// Its APPLY job is still queued.
		assertThat(user.post(actions(uploaded), replace(NA, "unknown")))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("too_many_active_jobs"));
		assertThat(user.post("/api/datasets/" + uploaded + "/scans", Map.of("type", "DISGUISED_NULLS")))
			.hasStatus(HttpStatus.CONFLICT);
	}

	@Test
	void versionsListTheirActionsAndAnOlderOneCanBeRestored() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID actionId = id(user.post(actions(datasetId), setNull(NA)));
		new WorkerResults(db).applied(datasetId, actionId, 2);

		assertThat(user.get("/api/datasets/" + datasetId + "/versions")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.length()", length -> length.assertThat().isEqualTo(2))
			.hasPathSatisfying("$[0].version", version -> version.assertThat().isEqualTo(2))
			.hasPathSatisfying("$[0].current", current -> current.assertThat().isEqualTo(true))
			.hasPathSatisfying("$[0].action.type", type -> type.assertThat().isEqualTo("SET_NULL"))
			.hasPathSatisfying("$[0].action.cellsChanged", cells -> cells.assertThat().isEqualTo(5))
			.hasPathSatisfying("$[0].action.columnsChanged", columns -> columns.assertThat().isEqualTo(1))
			.hasPathSatisfying("$[0].action.scan", scan -> scan.assertThat().isNull())
			.hasPathSatisfying("$[1].version", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$[1].current", current -> current.assertThat().isEqualTo(false))
			.hasPathSatisfying("$[1].action", action -> action.assertThat().isNull());
		assertThat(user.get("/api/datasets/" + datasetId + "/profile?version=1")).hasStatusOk();
		assertThat(user.get("/api/datasets/" + datasetId + "/profile?version=3")).hasStatus(HttpStatus.NOT_FOUND);

		assertThat(user.post("/api/datasets/" + datasetId + "/versions/2/restore", Map.of()))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("already_current"));
		assertThat(user.post("/api/datasets/" + datasetId + "/versions/9/restore", Map.of())).hasStatus(HttpStatus.NOT_FOUND);

		MvcTestResult restore = user.post("/api/datasets/" + datasetId + "/versions/1/restore", Map.of());
		assertThat(restore).hasStatus(HttpStatus.ACCEPTED).bodyJson()
			.hasPathSatisfying("$.type", type -> type.assertThat().isEqualTo("RESTORE"))
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("APPLYING"))
			.hasPathSatisfying("$.baseVersion", version -> version.assertThat().isEqualTo(2))
			.hasPathSatisfying("$.params.targetVersion", target -> target.assertThat().isEqualTo(1));
		UUID restoreId = id(restore);
		Map<String, Object> job = db.sql("SELECT * FROM job WHERE action_id = ?").param(restoreId).query().singleRow();
		assertThat(job).containsEntry("type", "APPLY").containsEntry("status", "QUEUED").containsEntry("dataset_id", datasetId);
	}

	@Test
	void restoreAlsoStartsThroughTheActionsEndpoint() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		new WorkerResults(db).applied(datasetId, id(user.post(actions(datasetId), setNull(NA))), 2);

		assertThat(user.post(actions(datasetId), Map.of("type", "RESTORE"))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(actions(datasetId), Map.of("type", "RESTORE", "params", setNull(NA).get("params"))))
			.hasStatus(HttpStatus.BAD_REQUEST);
		MvcTestResult restore = user.post(actions(datasetId), Map.of("type", "RESTORE", "params", Map.of("type", "RESTORE", "targetVersion", 1)));

		assertThat(restore).hasStatus(HttpStatus.CREATED).bodyJson()
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("APPLYING"))
			.hasPathSatisfying("$.params.type", type -> type.assertThat().isEqualTo("RESTORE"))
			.hasPathSatisfying("$.params.targetVersion", target -> target.assertThat().isEqualTo(1));
		String params = db.sql("SELECT params::text FROM action WHERE id = ?").param(id(restore)).query(String.class).single();
		assertThat(json.readTree(params).get("type").asString()).isEqualTo("RESTORE");
	}

	@Test
	void eventStreamFollowsAnActionsJobUntilItIsDone() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID actionId = id(user.post(actions(datasetId), setNull(NA)));

		CompletableFuture.runAsync(() -> new WorkerResults(db).applied(datasetId, actionId, 2),
				CompletableFuture.delayedExecutor(1500, TimeUnit.MILLISECONDS));
		MvcTestResult stream = mvc.get().uri("/api/datasets/" + datasetId + "/events").cookie(user.session.cookie())
			.exchange(Duration.ofSeconds(15));

		String body = stream.getResponse().getContentAsString();
		assertThat(body.indexOf("\"phase\":\"WORKING\"")).isNotNegative().isLessThan(body.indexOf("\"phase\":\"READY\""));
	}

	@Test
	void otherUsersActionsAndVersionsAreNotFound() throws Exception {
		Browser owner = browser();
		UUID datasetId = ready(owner);
		UUID otherDataset = ready(owner);
		UUID actionId = id(owner.post(actions(datasetId), setNull(NA)));
		Browser other = browser();

		String base = "/api/datasets/" + datasetId;
		assertThat(other.post(base + "/actions", setNull(NA))).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.get(base + "/actions/" + actionId)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.post(base + "/versions/1/restore", Map.of())).hasStatus(HttpStatus.NOT_FOUND);
		// An action id from another dataset is not found either.
		assertThat(owner.get("/api/datasets/" + otherDataset + "/actions/" + actionId)).hasStatus(HttpStatus.NOT_FOUND);
	}

	private static String actions(UUID datasetId) {
		return "/api/datasets/" + datasetId + "/actions";
	}

	private static Map<String, Object> column(int position, List<String> values, boolean blanks) {
		return Map.of("position", position, "values", values, "blanks", blanks);
	}

	/** A start body for SET_NULL with these columns. */
	private static Map<String, Object> setNull(List<Map<String, Object>> columns) {
		return Map.of("type", "SET_NULL", "params", Map.of("type", "SET_NULL", "selection", Map.of("columns", columns)));
	}

	/** A start body for REPLACE with these columns. */
	private static Map<String, Object> replace(List<Map<String, Object>> columns, String replacement) {
		return Map.of("type", "REPLACE",
				"params", Map.of("type", "REPLACE", "selection", Map.of("columns", columns), "replacement", replacement));
	}

	private static Map<String, Object> withScan(Map<String, Object> body, UUID scanId) {
		Map<String, Object> withScan = new HashMap<>(body);
		withScan.put("scanId", scanId.toString());
		return withScan;
	}

	private Browser browser() {
		return new Browser(mvc, json, kratos.signIn(true));
	}

	/** Uploaded, confirmed and profiled: version 1. */
	private UUID ready(Browser user) throws Exception {
		UUID datasetId = user.uploadAndConfirm("customers.csv", CSV);
		new WorkerResults(db).profiled(datasetId);
		return datasetId;
	}

	/**
	 * A DISGUISED_NULLS scan of the current version, its result written as the worker would.
	 *
	 * @param columns the positions it looks at; null for every column
	 */
	private UUID scanned(Browser user, UUID datasetId, List<Integer> columns) throws Exception {
		Map<String, Object> body = new HashMap<>(Map.of("type", "DISGUISED_NULLS"));
		body.put("columns", columns);
		MvcTestResult started = user.post("/api/datasets/" + datasetId + "/scans", body);
		assertThat(started).hasStatus(HttpStatus.CREATED);
		UUID scanId = id(started);
		new WorkerResults(db).scanned(scanId, SCAN_RESULT);
		return scanId;
	}

	private UUID id(MvcTestResult result) throws Exception {
		return UUID.fromString(json.readTree(result.getResponse().getContentAsString()).get("id").asString());
	}

}
