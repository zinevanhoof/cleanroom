package com.zinevanhoof.cleanroom.scan;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.zinevanhoof.cleanroom.Browser;
import com.zinevanhoof.cleanroom.KratosTestSupport;
import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.WorkerResults;
import org.assertj.core.api.InstanceOfAssertFactories;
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
 * Scans through the API: drafting, starting, reading and discarding one, and the rules around them (owner scoping, a
 * ready dataset, one active job). Worker results are written to the database directly (the worker is off, so queued jobs
 * stay QUEUED).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ScanTests {

	private static final byte[] CSV = "id,country\n1,Belgium\n2,n/a\n".getBytes(StandardCharsets.UTF_8);

	private static final String RESULT = """
			{"type":"DISGUISED_NULLS","aiAvailable":true,"aiMessage":null,"detectorAvailable":true,"columns":[{"position":1,"name":"country",
			 "dataType":"VARCHAR","blankCount":0,"candidates":[{"value":"n/a","count":1,"shape":"a/a","verdict":"NULL",
			 "reason":"placeholder","detectorScore":6.5}]}]}""";

	private static final Map<String, Object> START = Map.of("type", "DISGUISED_NULLS");

	@Autowired
	MockMvcTester mvc;

	@Autowired
	KratosTestSupport kratos;

	@Autowired
	JsonMapper json;

	@Autowired
	JdbcClient db;

	@Test
	void aNewScanIsADraftUntilItIsStarted() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		String scans = "/api/datasets/" + datasetId + "/scans";

		MvcTestResult drafted = user.post(scans, START);

		assertThat(drafted).hasStatus(HttpStatus.CREATED).bodyJson()
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("DRAFT"))
			.hasPathSatisfying("$.scope", scope -> scope.assertThat().isNull());
		UUID scanId = id(drafted);
		assertThat(db.sql("SELECT count(*) FROM job WHERE scan_id = ?").param(scanId).query(Long.class).single()).isZero();
		assertThat(user.get("/api/datasets/" + datasetId)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.phase", phase -> phase.assertThat().isEqualTo("READY"))
			.hasPathSatisfying("$.openScans[0].status", status -> status.assertThat().isEqualTo("DRAFT"));

		MvcTestResult started = user.post(scans + "/" + scanId + "/start", Map.of());

		assertThat(started).hasStatus(HttpStatus.ACCEPTED).bodyJson()
			.hasPathSatisfying("$.type", type -> type.assertThat().isEqualTo("DISGUISED_NULLS"))
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("SCANNING"))
			// It looks at the version that is current when its job starts.
			.hasPathSatisfying("$.baseVersion", version -> version.assertThat().isNull())
			.hasPathSatisfying("$.result", result -> result.assertThat().isNull());
		Map<String, Object> job = db.sql("SELECT * FROM job WHERE scan_id = ?").param(scanId).query().singleRow();
		assertThat(job).containsEntry("type", "SCAN").containsEntry("status", "QUEUED").containsEntry("dataset_id", datasetId)
			.containsEntry("action_id", null);
		assertThat(user.get("/api/datasets/" + datasetId)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.phase", phase -> phase.assertThat().isEqualTo("WORKING"))
			.hasPathSatisfying("$.currentVersion", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.job.type", type -> type.assertThat().isEqualTo("SCAN"))
			.hasPathSatisfying("$.job.scanId", id -> id.assertThat().isEqualTo(scanId.toString()))
			.hasPathSatisfying("$.openScans[0].status", status -> status.assertThat().isEqualTo("SCANNING"));

		// Once started it is no longer a draft.
		assertThat(user.post(scans + "/" + scanId + "/start", Map.of())).hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("not_a_draft"));
		assertThat(user.putJson(scans + "/" + scanId, Map.of("columns", List.of(1)))).hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("not_a_draft"));
	}

	@Test
	void aDraftsColumnsCanBeChosen() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		String scans = "/api/datasets/" + datasetId + "/scans";

		assertThat(user.post(scans, Map.of("type", "DISGUISED_NULLS", "columns", List.of(7)))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(scans, Map.of("type", "DISGUISED_NULLS", "columns", List.of(1, 1)))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(scans, Map.of("columns", List.of(1)))).hasStatus(HttpStatus.BAD_REQUEST);

		MvcTestResult drafted = user.post(scans, Map.of("type", "DISGUISED_NULLS", "columns", List.of(1)));
		assertThat(drafted).hasStatus(HttpStatus.CREATED).bodyJson()
			.hasPathSatisfying("$.scope", scope -> scope.assertThat().asInstanceOf(InstanceOfAssertFactories.LIST).containsExactly(1));
		String draft = scans + "/" + id(drafted);

		// Sorted; an empty list is every column.
		assertThat(user.putJson(draft, Map.of("columns", List.of(1, 0)))).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.scope", scope -> scope.assertThat().asInstanceOf(InstanceOfAssertFactories.LIST).containsExactly(0, 1));
		assertThat(user.putJson(draft, Map.of("columns", List.of(7)))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.putJson(draft, Map.of("columns", List.of()))).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.scope", scope -> scope.assertThat().isNull());
		assertThat(user.putJson(draft, Map.of("columns", List.of(0)))).hasStatusOk();

		assertThat(user.post(draft + "/start", Map.of())).hasStatus(HttpStatus.ACCEPTED).bodyJson()
			.hasPathSatisfying("$.scope", scope -> scope.assertThat().asInstanceOf(InstanceOfAssertFactories.LIST).containsExactly(0));
	}

	@Test
	void aClosedDraftIsDeleted() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID scanId = id(user.post("/api/datasets/" + datasetId + "/scans", START));

		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + scanId + "/discard", Map.of())).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(db.sql("SELECT count(*) FROM scan WHERE id = ?").param(scanId).query(Long.class).single()).isZero();
		assertThat(user.get("/api/datasets/" + datasetId)).bodyJson()
			.hasPathSatisfying("$.openScans.length()", length -> length.assertThat().isEqualTo(0));
		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + scanId + "/start", Map.of())).hasStatus(HttpStatus.NOT_FOUND);
	}

	@Test
	void theResultIsShownOnceScanned() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID scanId = scanned(user, datasetId);

		assertThat(user.get("/api/datasets/" + datasetId + "/scans/" + scanId)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("SCANNED"))
			.hasPathSatisfying("$.result.type", type -> type.assertThat().isEqualTo("DISGUISED_NULLS"))
			.hasPathSatisfying("$.result.columns[0].candidates[0].value", value -> value.assertThat().isEqualTo("n/a"))
			.hasPathSatisfying("$.result.columns[0].candidates[0].verdict", verdict -> verdict.assertThat().isEqualTo("NULL"))
			.hasPathSatisfying("$.result.columns[0].candidates[0].detectorScore", score -> score.assertThat().isEqualTo(6.5))
			.hasPathSatisfying("$.result.detectorAvailable", available -> available.assertThat().isEqualTo(true));
		assertThat(user.get("/api/datasets/" + datasetId)).bodyJson()
			.hasPathSatisfying("$.phase", phase -> phase.assertThat().isEqualTo("READY"))
			.hasPathSatisfying("$.openScans[0].id", id -> id.assertThat().isEqualTo(scanId.toString()))
			.hasPathSatisfying("$.openScans[0].status", status -> status.assertThat().isEqualTo("SCANNED"))
			.hasPathSatisfying("$.openScans[0].baseVersion", version -> version.assertThat().isEqualTo(1));
		// Looking changes nothing: no action, no new version.
		assertThat(db.sql("SELECT count(*) FROM action WHERE dataset_id = ?").param(datasetId).query(Long.class).single()).isZero();
		assertThat(user.get("/api/datasets/" + datasetId + "/versions")).bodyJson()
			.hasPathSatisfying("$.length()", length -> length.assertThat().isEqualTo(1));
	}

	@Test
	void severalScansStayOpenUntilTheyAreClosed() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID first = scanned(user, datasetId);
		UUID second = scanned(user, datasetId);

		assertThat(status(first)).isEqualTo("SCANNED");
		assertThat(user.get("/api/datasets/" + datasetId)).bodyJson()
			.hasPathSatisfying("$.openScans.length()", length -> length.assertThat().isEqualTo(2))
			.hasPathSatisfying("$.openScans[0].id", id -> id.assertThat().isEqualTo(first.toString()));

		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + second + "/discard", Map.of())).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(status(second)).isEqualTo("DISCARDED");
		// Closing twice is fine.
		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + second + "/discard", Map.of())).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(user.get("/api/datasets/" + datasetId)).bodyJson()
			.hasPathSatisfying("$.openScans.length()", length -> length.assertThat().isEqualTo(1));
	}

	@Test
	void scansOfAReadyDatasetQueueUpAndAQueuedOneCanBeClosed() throws Exception {
		Browser user = browser();
		UUID uploaded = user.uploadAndConfirm("customers.csv", CSV);
		assertThat(user.post("/api/datasets/" + uploaded + "/scans", START))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("dataset_not_ready"));
		new WorkerResults(db).profiled(uploaded);

		UUID first = started(user, uploaded);
		UUID second = started(user, uploaded);
		assertThat(db.sql("SELECT count(*) FROM job WHERE dataset_id = ? AND status = 'QUEUED'").param(uploaded)
			.query(Long.class).single()).isEqualTo(2);

		// Closing a queued scan takes its job out of the queue.
		assertThat(user.post("/api/datasets/" + uploaded + "/scans/" + first + "/discard", Map.of())).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(db.sql("SELECT count(*) FROM job WHERE scan_id = ?").param(first).query(Long.class).single()).isZero();
		assertThat(user.get("/api/datasets/" + uploaded)).bodyJson()
			.hasPathSatisfying("$.jobs.length()", length -> length.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.jobs[0].scanId", id -> id.assertThat().isEqualTo(second.toString()));
	}

	@Test
	void aClosedScanCanBeReopenedAndOneClosedBeforeItFinishedIsQueuedAgain() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID finished = scanned(user, datasetId);
		UUID running = started(user, datasetId);
		UUID queued = started(user, datasetId);
		db.sql("UPDATE job SET status = 'RUNNING', claimed_by = 'elsewhere', heartbeat_at = now() WHERE scan_id = ?")
			.param(running).update();

		for (UUID scan : List.of(finished, running, queued))
			assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + scan + "/discard", Map.of())).hasStatus(HttpStatus.NO_CONTENT);
		// The running scan's job goes too: its worker finds its claim gone and discards its work.
		assertThat(db.sql("SELECT count(*) FROM job WHERE scan_id IN (?, ?)").params(running, queued)
			.query(Long.class).single()).isZero();

		// A finished scan comes back as it was.
		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + finished + "/reopen", Map.of())).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("SCANNED"))
			.hasPathSatisfying("$.baseVersion", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.result.type", type -> type.assertThat().isEqualTo("DISGUISED_NULLS"));
		// One closed while running or queued is queued again, at the back, in the order they were reopened.
		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + queued + "/reopen", Map.of())).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("SCANNING"));
		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + running + "/reopen", Map.of())).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("SCANNING"))
			.hasPathSatisfying("$.baseVersion", version -> version.assertThat().isNull());
		String queuedId = queued.toString();
		String runningId = running.toString();
		assertThat(user.get("/api/datasets/" + datasetId)).bodyJson()
			.hasPathSatisfying("$.jobs.length()", length -> length.assertThat().isEqualTo(2))
			.hasPathSatisfying("$.jobs[0].scanId", id -> id.assertThat().isEqualTo(queuedId))
			.hasPathSatisfying("$.jobs[0].status", status -> status.assertThat().isEqualTo("QUEUED"))
			.hasPathSatisfying("$.jobs[1].scanId", id -> id.assertThat().isEqualTo(runningId))
			.hasPathSatisfying("$.openScans.length()", length -> length.assertThat().isEqualTo(3));

		// Reopening an open scan changes nothing.
		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + finished + "/reopen", Map.of())).hasStatusOk();
		assertThat(db.sql("SELECT count(*) FROM job WHERE scan_id = ? AND status = 'QUEUED'").param(finished)
			.query(Long.class).single()).isZero();
	}

	@Test
	void eventStreamFollowsAScansJobUntilItIsDone() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID scanId = started(user, datasetId);

		String body = user.events(datasetId, () -> new WorkerResults(db).scanned(scanId, RESULT));

		assertThat(body.indexOf("\"phase\":\"WORKING\"")).isNotNegative().isLessThan(body.indexOf("\"phase\":\"READY\""));
	}

	@Test
	void otherUsersScansAreNotFound() throws Exception {
		Browser owner = browser();
		UUID datasetId = ready(owner);
		UUID scanId = scanned(owner, datasetId);
		Browser other = browser();

		String base = "/api/datasets/" + datasetId;
		assertThat(other.post(base + "/scans", START)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.putJson(base + "/scans/" + scanId, Map.of())).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.post(base + "/scans/" + scanId + "/start", Map.of())).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.get(base + "/scans/" + scanId)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.post(base + "/scans/" + scanId + "/discard", Map.of())).hasStatus(HttpStatus.NOT_FOUND);
		// A scan id from another dataset is not found either.
		UUID otherDataset = ready(owner);
		assertThat(owner.get("/api/datasets/" + otherDataset + "/scans/" + scanId)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(status(scanId)).isEqualTo("SCANNED");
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

	/** Drafted and started: its SCAN job is queued. */
	private UUID started(Browser user, UUID datasetId) throws Exception {
		MvcTestResult drafted = user.post("/api/datasets/" + datasetId + "/scans", START);
		assertThat(drafted).hasStatus(HttpStatus.CREATED);
		UUID scanId = id(drafted);
		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + scanId + "/start", Map.of())).hasStatus(HttpStatus.ACCEPTED);
		return scanId;
	}

	/** Started, and its result written as the worker would. */
	private UUID scanned(Browser user, UUID datasetId) throws Exception {
		UUID scanId = started(user, datasetId);
		new WorkerResults(db).scanned(scanId, RESULT);
		return scanId;
	}

	private UUID id(MvcTestResult result) throws Exception {
		return UUID.fromString(json.readTree(result.getResponse().getContentAsString()).get("id").asString());
	}

	private String status(UUID scanId) {
		return db.sql("SELECT status FROM scan WHERE id = ?").param(scanId).query(String.class).single();
	}

}
