package com.zinevanhoof.cleanroom.action;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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
 * Actions and versions through the API: drafts (created, edited, deleted, applied), the checks when one is applied
 * (owner scoping, a ready dataset, the input and value, parts bound to their version), queued jobs, and restoring a
 * version. Worker results are written to the database directly (the worker is off, so queued jobs stay QUEUED).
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

	/** id is a number, so a value set there must cast to BIGINT. */
	private static final String TYPED_COLUMNS = """
			[{"position":0,"name":"id","type":"BIGINT"},{"position":1,"name":"country","type":"VARCHAR"}]""";

	/** Column 1 renamed, as a later version might have it. */
	private static final String RENAMED_COLUMNS = """
			[{"position":0,"name":"id","type":"VARCHAR"},{"position":1,"name":"land","type":"VARCHAR"}]""";

	private static final Map<String, Object> NA = typed(1, "country", List.of("n/a"), false);

	private static final Map<String, Object> EMPTY = Map.of("kind", "NULL");

	@Autowired
	MockMvcTester mvc;

	@Autowired
	KratosTestSupport kratos;

	@Autowired
	JsonMapper json;

	@Autowired
	JdbcClient db;

	@Test
	void aDraftIsStoredEditedAndDeletedWithoutAJob() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);

		MvcTestResult created = user.post(actions(datasetId), draft(List.of(), null));
		assertThat(created).hasStatus(HttpStatus.CREATED).bodyJson()
			.hasPathSatisfying("$.type", type -> type.assertThat().isEqualTo("SET_VALUE"))
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("DRAFT"))
			.hasPathSatisfying("$.baseVersion", version -> version.assertThat().isNull())
			.hasPathSatisfying("$.params.parts.length()", parts -> parts.assertThat().isEqualTo(0))
			.hasPathSatisfying("$.params.newValue", value -> value.assertThat().isNull());
		UUID draftId = id(created);
		String draft = actions(datasetId) + "/" + draftId;

		assertThat(user.putJson(draft, draft(List.of(NA), Map.of("kind", "TEXT", "text", "unknown")))).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.params.parts[0].kind", kind -> kind.assertThat().isEqualTo("MATCHING"))
			.hasPathSatisfying("$.params.parts[0].values[0]", value -> value.assertThat().isEqualTo("n/a"))
			.hasPathSatisfying("$.params.parts[0].from.kind", from -> from.assertThat().isEqualTo("TYPED"))
			.hasPathSatisfying("$.params.newValue.text", text -> text.assertThat().isEqualTo("unknown"));
		// Stored with its type and kinds, so the APPLY job reads it back as SET_VALUE params.
		String params = db.sql("SELECT params::text FROM action WHERE id = ?").param(draftId).query(String.class).single();
		assertThat(json.readTree(params).get("type").asString()).isEqualTo("SET_VALUE");
		assertThat(json.readTree(params).get("parts").get(0).get("kind").asString()).isEqualTo("MATCHING");
		assertThat(db.sql("SELECT count(*) FROM job WHERE action_id = ?").param(draftId).query(Long.class).single()).isZero();

		// Its tab survives a reload: the dataset lists it.
		assertThat(user.get("/api/datasets/" + datasetId)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.phase", phase -> phase.assertThat().isEqualTo("READY"))
			.hasPathSatisfying("$.drafts[0].id", id -> id.assertThat().isEqualTo(draftId.toString()))
			.hasPathSatisfying("$.drafts[0].status", status -> status.assertThat().isEqualTo("DRAFT"));

		assertThat(user.delete(draft)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(user.get(draft)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(user.get("/api/datasets/" + datasetId)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.drafts.length()", drafts -> drafts.assertThat().isEqualTo(0));
	}

	@Test
	void applyingADraftQueuesItsJobAndEndsItsEditing() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID draftId = id(user.post(actions(datasetId), draft(List.of(NA), EMPTY)));
		String draft = actions(datasetId) + "/" + draftId;

		assertThat(user.post(draft + "/apply", Map.of())).hasStatus(HttpStatus.ACCEPTED).bodyJson()
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("APPLYING"))
			.hasPathSatisfying("$.baseVersion", version -> version.assertThat().isEqualTo(1));
		Map<String, Object> job = db.sql("SELECT * FROM job WHERE action_id = ?").param(draftId).query().singleRow();
		assertThat(job).containsEntry("type", "APPLY").containsEntry("status", "QUEUED").containsEntry("dataset_id", datasetId);
		assertThat(user.get("/api/datasets/" + datasetId)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.phase", phase -> phase.assertThat().isEqualTo("WORKING"))
			.hasPathSatisfying("$.job.actionId", id -> id.assertThat().isEqualTo(draftId.toString()))
			.hasPathSatisfying("$.jobs.length()", jobs -> jobs.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.drafts[0].status", status -> status.assertThat().isEqualTo("APPLYING"));

		for (MvcTestResult refused : List.of(user.putJson(draft, draft(List.of(), null)), user.post(draft + "/apply", Map.of())))
			assertThat(refused).hasStatus(HttpStatus.CONFLICT).bodyJson()
				.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("not_a_draft"));
	}

	@Test
	void theInputAndValueAreCheckedWhenADraftIsApplied() throws Exception {
		Browser user = browser();
		UUID datasetId = user.uploadAndConfirm("customers.csv", CSV);
		new WorkerResults(db).profiled(datasetId, 1, 2, TYPED_COLUMNS);
		Map<String, Object> wholeId = range(null, null, List.of(column(0, "id")));

		assertBadRequest(user, datasetId, draft(List.of(), EMPTY), "Choose what to change");
		assertBadRequest(user, datasetId, draft(List.of(NA), null), "Choose the value to set");
		assertBadRequest(user, datasetId, draft(List.of(typed(1, "country", List.of(), false)), EMPTY), "choose at least one value");
		assertBadRequest(user, datasetId, draft(List.of(typed(1, "country", List.of("x".repeat(1001)), false)), EMPTY), "1 to 1000");
		assertBadRequest(user, datasetId, draft(List.of(wholeId), Map.of("kind", "BLANK")), "Blank text only fits text columns: id (BIGINT)");
		assertBadRequest(user, datasetId, draft(List.of(wholeId), Map.of("kind", "TEXT", "text", "unknown")), "not a valid BIGINT for column id");
		assertBadRequest(user, datasetId, draft(List.of(wholeId), Map.of("kind", "TEXT", "text", "")), "1 to 1000");
		assertBadRequest(user, datasetId, draft(List.of(range(1, Map.of("from", 0, "to", 5), null)), EMPTY), "not in this version");
		assertBadRequest(user, datasetId, draft(List.of(range(null, null, null)), EMPTY), "Choose rows, columns or both");
		// A column that is not there (any more) is a part made for another version.
		assertThat(apply(user, datasetId, draft(List.of(typed(7, "gone", List.of("x"), false)), EMPTY)))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("stale_input"));
		assertThat(db.sql("SELECT count(*) FROM job WHERE action_id IS NOT NULL AND dataset_id = ?").param(datasetId)
			.query(Long.class).single()).isZero();

		// Typed values, blanks only, whole rows and a value that casts are all fine.
		assertThat(apply(user, datasetId, draft(List.of(typed(1, "country", List.of("N.V.T."), true),
				range(1, Map.of("from", 0, "to", 1), null), wholeId), Map.of("kind", "TEXT", "text", "0"))))
			.hasStatus(HttpStatus.ACCEPTED);
	}

	@Test
	void partsFromAScanOrOfRowsOnlyApplyToTheVersionTheyWereMadeOn() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID scanId = scanned(user, datasetId, List.of(1));
		Map<String, Object> fromScan = fromScan(1, "country", List.of("n/a"), scanId);

		MvcTestResult first = apply(user, datasetId, draft(List.of(fromScan), EMPTY));
		assertThat(first).hasStatus(HttpStatus.ACCEPTED);
		new WorkerResults(db).applied(datasetId, id(first), 2);
		// The scan stays open, but what it found was on version 1.
		assertThat(db.sql("SELECT status FROM scan WHERE id = ?").param(scanId).query(String.class).single()).isEqualTo("SCANNED");

		assertThat(apply(user, datasetId, draft(List.of(fromScan), Map.of("kind", "TEXT", "text", "BE"))))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("stale_input"))
			.hasPathSatisfying("$.message", message -> message.assertThat().asString()
				.contains("scan of version 1").contains("this is version 2"));
		assertThat(apply(user, datasetId, draft(List.of(range(1, Map.of("from", 0, "to", 0), null)), EMPTY)))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.message", message -> message.assertThat().asString().contains("picked on version 1"));

		// Typed values and whole columns follow the data.
		MvcTestResult second = apply(user, datasetId, draft(List.of(typed(1, "country", List.of("Belgium"), false),
				range(null, null, List.of(column(0, "id")))), Map.of("kind", "TEXT", "text", "BE")));
		assertThat(second).hasStatus(HttpStatus.ACCEPTED).bodyJson()
			.hasPathSatisfying("$.baseVersion", version -> version.assertThat().isEqualTo(2));
		new WorkerResults(db).applied(datasetId, id(second), 3, RENAMED_COLUMNS);

		// ...while their columns are still there: version 3 renamed country.
		assertThat(apply(user, datasetId, draft(List.of(NA), EMPTY)))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.message", message -> message.assertThat().asString().contains("Column country changed"));

		assertThat(user.get("/api/datasets/" + datasetId + "/versions")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$[0].action.type", type -> type.assertThat().isEqualTo("SET_VALUE"))
			.hasPathSatisfying("$[0].action.scans.length()", scans -> scans.assertThat().isEqualTo(0))
			.hasPathSatisfying("$[0].action.fromGrid", grid -> grid.assertThat().isEqualTo(true))
			.hasPathSatisfying("$[0].action.newValue.text", text -> text.assertThat().isEqualTo("BE"))
			.hasPathSatisfying("$[0].action.columnsChanged", columns -> columns.assertThat().isEqualTo(2))
			.hasPathSatisfying("$[0].action.baseVersion", version -> version.assertThat().isEqualTo(2))
			.hasPathSatisfying("$[1].action.scans[0]", scan -> scan.assertThat().isEqualTo("DISGUISED_NULLS"))
			.hasPathSatisfying("$[1].action.fromGrid", grid -> grid.assertThat().isEqualTo(false))
			.hasPathSatisfying("$[1].action.newValue.kind", kind -> kind.assertThat().isEqualTo("NULL"));
	}

	@Test
	void aScanPartNeedsAnOpenFinishedScanThatLookedAtItsColumn() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID scanId = scanned(user, datasetId, List.of(1));
		UUID otherDataset = ready(user);

		assertBadRequest(user, datasetId, draft(List.of(fromScan(0, "id", List.of("1"), scanId)), EMPTY), "not part of its scan");
		assertThat(apply(user, otherDataset, draft(List.of(fromScan(1, "country", List.of("n/a"), scanId)), EMPTY)))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.message", message -> message.assertThat().asString().contains("was closed"));

		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + scanId + "/discard", Map.of())).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(apply(user, datasetId, draft(List.of(fromScan(1, "country", List.of("n/a"), scanId)), EMPTY)))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("stale_input"));
	}

	@Test
	void jobsOfADatasetQueueUpInsteadOfBeingRefused() throws Exception {
		Browser user = browser();
		UUID uploaded = user.uploadAndConfirm("customers.csv", CSV);
		assertThat(user.post(actions(uploaded), draft(List.of(NA), EMPTY)))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("dataset_not_ready"));
		new WorkerResults(db).profiled(uploaded);

		MvcTestResult first = apply(user, uploaded, draft(List.of(NA), EMPTY));
		assertThat(first).hasStatus(HttpStatus.ACCEPTED);
		MvcTestResult scan = user.post("/api/datasets/" + uploaded + "/scans", Map.of("type", "DISGUISED_NULLS"));
		assertThat(scan).hasStatus(HttpStatus.CREATED);
		assertThat(user.post("/api/datasets/" + uploaded + "/scans/" + id(scan) + "/start", Map.of())).hasStatus(HttpStatus.ACCEPTED);
		MvcTestResult second = apply(user, uploaded, draft(List.of(NA), Map.of("kind", "BLANK")));
		assertThat(second).hasStatus(HttpStatus.ACCEPTED);

		String firstId = id(first).toString();
		String scanId = id(scan).toString();
		String secondId = id(second).toString();
		assertThat(user.get("/api/datasets/" + uploaded)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.phase", phase -> phase.assertThat().isEqualTo("WORKING"))
			.hasPathSatisfying("$.jobs.length()", jobs -> jobs.assertThat().isEqualTo(3))
			.hasPathSatisfying("$.jobs[0].actionId", id -> id.assertThat().isEqualTo(firstId))
			.hasPathSatisfying("$.jobs[1].scanId", id -> id.assertThat().isEqualTo(scanId))
			.hasPathSatisfying("$.jobs[2].actionId", id -> id.assertThat().isEqualTo(secondId))
			.hasPathSatisfying("$.job.actionId", id -> id.assertThat().isEqualTo(firstId))
			.hasPathSatisfying("$.openScans[0].baseVersion", version -> version.assertThat().isNull());
	}

	@Test
	void closingAnActionWhoseApplyIsQueuedTakesItOutButOneBeingAppliedCannotBeStopped() throws Exception {
		Browser user = browser();
		UUID datasetId = user.uploadAndConfirm("customers.csv", CSV);
		new WorkerResults(db).profiled(datasetId);
		UUID running = id(apply(user, datasetId, draft(List.of(NA), EMPTY)));
		UUID queued = id(apply(user, datasetId, draft(List.of(NA), Map.of("kind", "BLANK"))));
		db.sql("UPDATE job SET status = 'RUNNING', claimed_by = 'elsewhere', heartbeat_at = now() WHERE action_id = ?")
			.param(running).update();

		assertThat(user.delete(actions(datasetId) + "/" + queued)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(db.sql("SELECT count(*) FROM action WHERE id = ?").param(queued).query(Long.class).single()).isZero();
		assertThat(db.sql("SELECT count(*) FROM job WHERE action_id = ?").param(queued).query(Long.class).single()).isZero();

		// It may already have written to the lake, so it finishes; its new version can be undone instead.
		assertThat(user.delete(actions(datasetId) + "/" + running)).hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("already_applying"));
		assertThat(user.get(actions(datasetId) + "/" + running)).bodyJson()
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("APPLYING"));
	}

	@Test
	void versionsListTheirActionsAndAnOlderOneCanBeRestored() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID actionId = id(apply(user, datasetId, draft(List.of(NA), EMPTY)));
		new WorkerResults(db).applied(datasetId, actionId, 2);

		assertThat(user.get("/api/datasets/" + datasetId + "/versions")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.length()", length -> length.assertThat().isEqualTo(2))
			.hasPathSatisfying("$[0].version", version -> version.assertThat().isEqualTo(2))
			.hasPathSatisfying("$[0].current", current -> current.assertThat().isEqualTo(true))
			.hasPathSatisfying("$[0].action.type", type -> type.assertThat().isEqualTo("SET_VALUE"))
			.hasPathSatisfying("$[0].action.cellsChanged", cells -> cells.assertThat().isEqualTo(5))
			.hasPathSatisfying("$[0].action.columnsChanged", columns -> columns.assertThat().isEqualTo(1))
			.hasPathSatisfying("$[1].version", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$[1].current", current -> current.assertThat().isEqualTo(false))
			.hasPathSatisfying("$[1].action", action -> action.assertThat().isNull());

		assertThat(user.post("/api/datasets/" + datasetId + "/versions/2/restore", Map.of()))
			.hasStatus(HttpStatus.CONFLICT).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("already_current"));
		assertThat(user.post("/api/datasets/" + datasetId + "/versions/9/restore", Map.of())).hasStatus(HttpStatus.NOT_FOUND);

		// Undo: restoring the version the action was applied to.
		MvcTestResult restore = user.post("/api/datasets/" + datasetId + "/versions/1/restore", Map.of());
		assertThat(restore).hasStatus(HttpStatus.ACCEPTED).bodyJson()
			.hasPathSatisfying("$.type", type -> type.assertThat().isEqualTo("RESTORE"))
			.hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("APPLYING"))
			.hasPathSatisfying("$.baseVersion", version -> version.assertThat().isEqualTo(2))
			.hasPathSatisfying("$.params.targetVersion", target -> target.assertThat().isEqualTo(1));
		assertThat(db.sql("SELECT status FROM job WHERE action_id = ?").param(id(restore)).query(String.class).single())
			.isEqualTo("QUEUED");
		// A restore is not a draft: it is not a tab.
		assertThat(user.get("/api/datasets/" + datasetId)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.drafts.length()", drafts -> drafts.assertThat().isEqualTo(0));
		assertThat(user.post(actions(datasetId), Map.of("params", Map.of("type", "RESTORE", "targetVersion", 1))))
			.hasStatus(HttpStatus.BAD_REQUEST);
	}

	@Test
	void eventStreamFollowsAnActionsJobUntilItIsDone() throws Exception {
		Browser user = browser();
		UUID datasetId = ready(user);
		UUID actionId = id(apply(user, datasetId, draft(List.of(NA), EMPTY)));

		String body = user.events(datasetId, () -> new WorkerResults(db).applied(datasetId, actionId, 2));

		assertThat(body.indexOf("\"phase\":\"WORKING\"")).isNotNegative().isLessThan(body.indexOf("\"phase\":\"READY\""));
	}

	@Test
	void otherUsersActionsAndVersionsAreNotFound() throws Exception {
		Browser owner = browser();
		UUID datasetId = ready(owner);
		UUID otherDataset = ready(owner);
		UUID draftId = id(owner.post(actions(datasetId), draft(List.of(NA), EMPTY)));
		Browser other = browser();

		String base = "/api/datasets/" + datasetId;
		String draft = actions(datasetId) + "/" + draftId;
		assertThat(other.post(base + "/actions", draft(List.of(NA), EMPTY))).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.get(draft)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.putJson(draft, draft(List.of(), null))).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.delete(draft)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.post(draft + "/apply", Map.of())).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.post(base + "/versions/1/restore", Map.of())).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(other.post(base + "/preview", Map.of("parts", List.of(NA)))).hasStatus(HttpStatus.NOT_FOUND);
		// An action id from another dataset is not found either.
		assertThat(owner.get(actions(otherDataset) + "/" + draftId)).hasStatus(HttpStatus.NOT_FOUND);
	}

	private void assertBadRequest(Browser user, UUID datasetId, Map<String, Object> draft, String message) throws Exception {
		assertThat(apply(user, datasetId, draft)).as(message)
			.hasStatus(HttpStatus.BAD_REQUEST).bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("invalid_request"))
			.hasPathSatisfying("$.message", found -> found.assertThat().asString().contains(message));
	}

	/** Creates a draft and applies it; the answer to applying. */
	private MvcTestResult apply(Browser user, UUID datasetId, Map<String, Object> draft) throws Exception {
		MvcTestResult created = user.post(actions(datasetId), draft);
		assertThat(created).hasStatus(HttpStatus.CREATED);
		return user.post(actions(datasetId) + "/" + id(created) + "/apply", Map.of());
	}

	private static String actions(UUID datasetId) {
		return "/api/datasets/" + datasetId + "/actions";
	}

	/** A create or update body for a SET_VALUE draft. */
	private static Map<String, Object> draft(List<Map<String, Object>> parts, Map<String, Object> value) {
		Map<String, Object> params = new HashMap<>(Map.of("type", "SET_VALUE", "parts", parts));
		params.put("newValue", value);
		return Map.of("params", params);
	}

	/** A MATCHING part the user typed. */
	private static Map<String, Object> typed(int position, String column, List<String> values, boolean blanks) {
		return Map.of("kind", "MATCHING", "position", position, "column", column, "values", values, "blanks", blanks,
				"from", Map.of("kind", "TYPED"));
	}

	/** A MATCHING part picked from a scan. */
	private static Map<String, Object> fromScan(int position, String column, List<String> values, UUID scanId) {
		return Map.of("kind", "MATCHING", "position", position, "column", column, "values", values, "blanks", false,
				"from", Map.of("kind", "SCAN", "scanId", scanId.toString()));
	}

	/** A RANGE part; null rows for whole columns, null columns for whole rows. */
	private static Map<String, Object> range(Integer version, Map<String, Object> rows, List<Map<String, Object>> columns) {
		Map<String, Object> range = new HashMap<>(Map.of("kind", "RANGE"));
		range.put("version", version);
		range.put("rows", rows);
		range.put("columns", columns);
		return range;
	}

	private static Map<String, Object> column(int position, String name) {
		return Map.of("position", position, "name", name);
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
		MvcTestResult drafted = user.post("/api/datasets/" + datasetId + "/scans", body);
		assertThat(drafted).hasStatus(HttpStatus.CREATED);
		UUID scanId = id(drafted);
		assertThat(user.post("/api/datasets/" + datasetId + "/scans/" + scanId + "/start", Map.of())).hasStatus(HttpStatus.ACCEPTED);
		new WorkerResults(db).scanned(scanId, SCAN_RESULT);
		return scanId;
	}

	private UUID id(MvcTestResult result) throws Exception {
		return UUID.fromString(json.readTree(result.getResponse().getContentAsString()).get("id").asString());
	}

}
