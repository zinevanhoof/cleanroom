package com.zinevanhoof.cleanroom.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
			.hasPathSatisfying("$[1].shapes[0].shape", shape -> shape.assertThat().isEqualTo("Aaaaaaa"))
			.hasPathSatisfying("$[1].shapeCount", count -> count.assertThat().isEqualTo(2))
			.hasPathSatisfying("$[1].sampleValues[0]", sample -> sample.assertThat().isEqualTo("Belgium"))
			.hasPathSatisfying("$[1].valueClusters[0].canonical", canonical -> canonical.assertThat().isEqualTo("Belgium"))
			.hasPathSatisfying("$[1].valueClusters[0].variants[1].similarity", similarity -> similarity.assertThat().isEqualTo(1.0));
	}

	@Test
	void eventStreamSendsStatusChangesUntilTheDatasetIsReady() throws Exception {
		Browser user = browser();
		UUID id = user.uploadAndConfirm("customers.csv", CSV);

		// The poller picks the change up while the stream is open.
		CompletableFuture.runAsync(() -> profiled(id), CompletableFuture.delayedExecutor(1500, TimeUnit.MILLISECONDS));
		MvcTestResult stream = mvc.get().uri("/api/datasets/" + id + "/events").cookie(user.session.cookie())
			.exchange(Duration.ofSeconds(15));

		assertThat(stream).hasStatusOk();
		String body = stream.getResponse().getContentAsString();
		assertThat(body).contains("event:status");
		assertThat(body.indexOf("\"phase\":\"QUEUED\"")).isNotNegative()
			.isLessThan(body.indexOf("\"phase\":\"READY\""));
	}

	@Test
	void otherUsersDatasetsAreNotFound() throws Exception {
		UUID id = browser().uploadAndConfirm("customers.csv", CSV);
		Browser other = browser();

		for (String path : new String[] { "", "/profile", "/events", "/versions", "/rows" })
			assertThat(other.get("/api/datasets/" + id + path)).as(path).hasStatus(HttpStatus.NOT_FOUND);
	}

	private Browser browser() {
		return new Browser(mvc, json, kratos.signIn(true));
	}

	private void profiled(UUID datasetId) {
		new WorkerResults(db).profiled(datasetId);
	}

}
