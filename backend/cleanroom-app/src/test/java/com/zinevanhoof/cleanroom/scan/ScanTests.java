package com.zinevanhoof.cleanroom.scan;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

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
 * Scans through the API: starting, reading and discarding one, and the rules around them (owner scoping, a ready
 * dataset, one active job). Worker results are written to the database directly (the worker is off, so queued jobs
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
	void startingAScanQueuesItOnTheCurrentVersion() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);

		MvcTestResult started = user.post("/api/datasets/" + datasetId + "/scans", START);

		assertThat(started).hasStatus(HttpStatus.CREATED).bodyJson()
			.hasPathSatisfying("$.scope", scope -> scope.assertThat().isNull())
			.hasPathSatisfying("$.type", type -> type.assertThat().isEqualTo("DISGUISED_NULLS"))
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("SCANNING"))
			.hasPathSatisfying("$.baseVersion", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.result", result -> result.assertThat().isNull());
		UUID scanId = id(started);
		Map<String, Object> job = db.sql("SELECT * FROM job WHERE scan_id = ?").param(scanId).query().singleRow();
		assertThat(job).containsEntry("type", "SCAN").containsEntry("status", "QUEUED").containsEntry("dataset_id", datasetId)
			.containsEntry("action_id", null);

		assertThat(user.get("/api/datasets/" + datasetId)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.phase", phase -> phase.assertThat().isEqualTo("WORKING"))
			.hasPathSatisfying("$.currentVersion", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.job.type", type -> type.assertThat().isEqualTo("SCAN"))
			.hasPathSatisfying("$.job.scanId", id -> id.assertThat().isEqualTo(scanId.toString()))
			.hasPathSatisfying("$.openScan.status", status -> status.assertThat().isEqualTo("SCANNING"));
	}

	@Test
	void aScanCanLookAtChosenColumnsOnly() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		String start = "/api/datasets/" + datasetId + "/scans";

		assertThat(user.post(start, Map.of("type", "DISGUISED_NULLS", "columns", List.of(7)))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(start, Map.of("type", "DISGUISED_NULLS", "columns", List.of(1, 1)))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.post(start, Map.of("columns", List.of(1)))).hasStatus(HttpStatus.BAD_REQUEST);

		assertThat(user.post(start, Map.of("type", "DISGUISED_NULLS", "columns", List.of(1)))).hasStatus(HttpStatus.CREATED)
			.bodyJson()
			.hasPathSatisfying("$.scope", scope -> scope.assertThat().asInstanceOf(InstanceOfAssertFactories.LIST).containsExactly(1));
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
			.hasPathSatisfying("$.openScan.id", id -> id.assertThat().isEqualTo(scanId.toString()))
			.hasPathSatisfying("$.openScan.status", status -> status.assertThat().isEqualTo("SCANNED"));
		// Looking changes nothing: no action, no new version.
		assertThat(db.sql("SELECT count(*) FROM action WHERE dataset_id = ?").param(datasetId).query(Long.class).single()).isZero();
		assertThat(user.get("/api/datasets/" + datasetId + "/versions")).bodyJson()
			.hasPathSatisfying("$.length()", length -> length.assertThat().isEqualTo(1));
	}

	@Test
	void aScanCanBeDiscardedOrIsDiscardedByTheNextOne() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID first = scanned(user, datasetId);

		UUID second = scanned(user, datasetId);
		assertThat(status(first)).isEqualTo("DISCARDED");

		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + second + "/discard", Map.of())).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(status(second)).isEqualTo("DISCARDED");
		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + second + "/discard", Map.of()))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("scan_not_ready"));
		assertThat(user.get("/api/datasets/" + datasetId)).bodyJson()
			.hasPathSatisfying("$.openScan", open -> open.assertThat().isNull());
	}

	@Test
	void aScanCanOnlyRunOnAReadyDatasetWithoutAnotherJob() throws Exception {
		Browser user = browser();
		UUID uploaded = user.uploadAndConfirm("customers.csv", CSV);
		assertThat(user.post("/api/datasets/" + uploaded + "/scans", START))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("dataset_not_ready"));
		new WorkerResults(db).profiled(uploaded);

		UUID scanId = id(user.post("/api/datasets/" + uploaded + "/scans", START));
		// Its SCAN job is still queued.
		assertThat(user.post("/api/datasets/" + uploaded + "/scans", START))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("too_many_active_jobs"));
		assertThat(user.post("/api/datasets/" + uploaded + "/scans/" + scanId + "/discard", Map.of()))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("scan_not_ready"));
	}

	@Test
	void eventStreamFollowsAScansJobUntilItIsDone() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID scanId = id(user.post("/api/datasets/" + datasetId + "/scans", START));

		CompletableFuture.runAsync(() -> new WorkerResults(db).scanned(scanId, RESULT),
				CompletableFuture.delayedExecutor(1500, TimeUnit.MILLISECONDS));
		MvcTestResult stream = mvc.get().uri("/api/datasets/" + datasetId + "/events").cookie(user.session.cookie())
			.exchange(Duration.ofSeconds(15));

		String body = stream.getResponse().getContentAsString();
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

	/** Started, and its result written as the worker would. */
	private UUID scanned(Browser user, UUID datasetId) throws Exception {
		MvcTestResult started = user.post("/api/datasets/" + datasetId + "/scans", START);
		assertThat(started).hasStatus(HttpStatus.CREATED);
		UUID scanId = id(started);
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
