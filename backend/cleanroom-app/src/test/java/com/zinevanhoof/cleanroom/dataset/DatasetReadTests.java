package com.zinevanhoof.cleanroom.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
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
import tools.jackson.databind.json.JsonMapper;

/** The dataset read endpoints and the SSE status stream, owner-scoped. Worker results are written to the DB directly. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DatasetReadTests {

	private static final byte[] CSV = "country\nBelgium\nbelgium\n".getBytes(StandardCharsets.UTF_8);

	@Autowired
	MockMvcTester mvc;

	@Autowired
	KratosTestSupport kratos;

	@Autowired
	JsonMapper json;

	@Autowired
	JdbcClient db;

	@Test
	void ownDatasetsAreListedNewestFirstWithTheirPhase() throws Exception {
		Browser user = browser();
		UUID queued = user.uploadAndConfirm("first.csv", CSV);
		profiled(queued);
		Browser.Upload uploading = user.create("second.csv", CSV.length);

		assertThat(user.get("/api/datasets")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.length()", length -> length.assertThat().isEqualTo(2))
			.hasPathSatisfying("$[0].id", id -> id.assertThat().isEqualTo(uploading.datasetId().toString()))
			.hasPathSatisfying("$[0].phase", phase -> phase.assertThat().isEqualTo("UPLOADING"))
			.hasPathSatisfying("$[1].phase", phase -> phase.assertThat().isEqualTo("READY"))
			.hasPathSatisfying("$[1].job.status", status -> status.assertThat().isEqualTo("DONE"));

		assertThat(browser().get("/api/datasets")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.length()", length -> length.assertThat().isEqualTo(0));
	}

	@Test
	void datasetShowsJobProgress() throws Exception {
		Browser user = browser();
		UUID id = user.uploadAndConfirm("customers.csv", CSV);

		assertThat(user.get("/api/datasets/" + id)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.phase", phase -> phase.assertThat().isEqualTo("QUEUED"))
			.hasPathSatisfying("$.sizeBytes", size -> size.assertThat().isEqualTo(CSV.length));

		db.sql("UPDATE job SET status = 'RUNNING', progress = 40, message = 'Profiling columns' WHERE dataset_id = ?").param(id).update();
		assertThat(user.get("/api/datasets/" + id)).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.phase", phase -> phase.assertThat().isEqualTo("PROFILING"))
			.hasPathSatisfying("$.job.progress", progress -> progress.assertThat().isEqualTo(40))
			.hasPathSatisfying("$.job.message", message -> message.assertThat().isEqualTo("Profiling columns"));
	}

	@Test
	void profileIsReturnedInColumnOrder() throws Exception {
		Browser user = browser();
		UUID id = user.uploadAndConfirm("customers.csv", CSV);
		profiled(id);

		assertThat(user.get("/api/datasets/" + id + "/profile")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$[0].name", name -> name.assertThat().isEqualTo("id"))
			.hasPathSatisfying("$[1].name", name -> name.assertThat().isEqualTo("country"))
			.hasPathSatisfying("$[1].version", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$[1].dataType", type -> type.assertThat().isEqualTo("VARCHAR"))
			.hasPathSatisfying("$[1].shapeCount", count -> count.assertThat().isEqualTo(2));
	}

	@Test
	void shapesComeAPageAtATimeMostCommonFirst() throws Exception {
		Browser user = browser();
		UUID id = user.uploadAndConfirm("customers.csv", CSV);
		profiled(id);

		assertThat(user.get("/api/datasets/" + id + "/shapes?column=1&limit=1")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.version", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.position", position -> position.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.offset", offset -> offset.assertThat().isEqualTo(0))
			.hasPathSatisfying("$.stored", stored -> stored.assertThat().isEqualTo(2))
			.hasPathSatisfying("$.shapeCount", count -> count.assertThat().isEqualTo(2))
			.hasPathSatisfying("$.shapes.length()", length -> length.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.shapes[0].shape", shape -> shape.assertThat().isEqualTo("Aaaaaaa"))
			.hasPathSatisfying("$.shapes[0].examples[0]", example -> example.assertThat().isEqualTo("Belgium"));
		assertThat(user.get("/api/datasets/" + id + "/shapes?version=1&column=1&offset=1&limit=50")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.offset", offset -> offset.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.shapes.length()", length -> length.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.shapes[0].shape", shape -> shape.assertThat().isEqualTo("aaaaaaa"));
		assertThat(user.get("/api/datasets/" + id + "/shapes?column=1&offset=2")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.shapes.length()", length -> length.assertThat().isEqualTo(0));
		assertThat(user.get("/api/datasets/" + id + "/shapes?column=2")).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(user.get("/api/datasets/" + id + "/shapes?column=0&version=9")).hasStatus(HttpStatus.NOT_FOUND);
	}

	@Test
	void eventStreamSendsStatusChangesUntilTheDatasetIsReady() throws Exception {
		Browser user = browser();
		UUID id = user.uploadAndConfirm("customers.csv", CSV);

		// The poller picks the change up while the stream is open.
		String body = user.events(id, () -> profiled(id));

		assertThat(body.indexOf("\"phase\":\"QUEUED\"")).isNotNegative()
			.isLessThan(body.indexOf("\"phase\":\"READY\""));
	}

	@Test
	void otherUsersDatasetsAreNotFound() throws Exception {
		UUID id = browser().uploadAndConfirm("customers.csv", CSV);
		Browser other = browser();

		for (String path : new String[] { "", "/profile", "/events", "/versions", "/rows", "/shapes?column=0" })
			assertThat(other.get("/api/datasets/" + id + path)).as(path).hasStatus(HttpStatus.NOT_FOUND);
	}

	private Browser browser() {
		return new Browser(mvc, json, kratos.signIn(true));
	}

	private void profiled(UUID datasetId) {
		new WorkerResults(db).profiled(datasetId);
	}

}
