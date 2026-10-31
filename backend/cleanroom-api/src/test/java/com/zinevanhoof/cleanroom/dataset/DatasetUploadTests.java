package com.zinevanhoof.cleanroom.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import com.zinevanhoof.cleanroom.KratosTestSupport;
import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.shared.messages.DatasetUploaded;
import com.zinevanhoof.cleanroom.shared.messages.Jobs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** Create → presigned PUT to Garage → confirm, with real Kratos sessions and the SPA CSRF flow. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DatasetUploadTests {

	private static final String TEST_QUEUE = "test.profile-requests";

	private static final byte[] CSV = "id,name\n1,Alice\n2,Bob\n".getBytes(StandardCharsets.UTF_8);

	@Autowired
	MockMvcTester mvc;

	@Autowired
	KratosTestSupport kratos;

	@Autowired
	DatasetRepository datasets;

	@Autowired
	JobRepository jobs;

	@Autowired
	AmqpAdmin amqpAdmin;

	@Autowired
	RabbitTemplate rabbit;

	@Autowired
	JsonMapper json;

	@Autowired
	JdbcClient db;

	@BeforeEach
	void bindTestQueue() {
		amqpAdmin.declareQueue(new Queue(TEST_QUEUE));
		amqpAdmin.declareBinding(BindingBuilder.bind(new Queue(TEST_QUEUE)).to(new DirectExchange(Jobs.EXCHANGE)).with(Jobs.PROFILE));
		amqpAdmin.purgeQueue(TEST_QUEUE);
	}

	@Test
	void uploadedFileIsConfirmedAndQueuedForProfiling() throws Exception {
		Browser user = browser();

		Browser.Upload upload = user.create("customers.csv", CSV.length);
		assertThat(upload.headers()).containsEntry("content-type", "text/csv").doesNotContainKeys("host", "content-length");
		assertThat(user.put(upload, CSV)).isEqualTo(200);

		assertThat(user.confirm(upload.datasetId())).hasStatus(HttpStatus.NO_CONTENT);

		Dataset dataset = datasets.findById(upload.datasetId()).orElseThrow();
		assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.UPLOADED);
		assertThat(dataset.getOwnerId()).isEqualTo(user.session.identityId());
		assertThat(dataset.getObjectKey()).isEqualTo(user.session.identityId() + "/" + dataset.getId() + "/original.csv");

		Object message = rabbit.receiveAndConvert(TEST_QUEUE, 10_000, ParameterizedTypeReference.forType(DatasetUploaded.class));
		assertThat(message).isInstanceOfSatisfying(DatasetUploaded.class, event -> {
			assertThat(event.datasetId()).isEqualTo(dataset.getId());
			assertThat(jobs.findById(event.jobId())).hasValueSatisfying(job -> {
				assertThat(job.getType()).isEqualTo(JobType.PROFILE);
				assertThat(job.getStatus()).isEqualTo(JobStatus.QUEUED);
			});
		});
	}

	@Test
	void unsupportedFileTypeIsRejected() {
		Browser user = browser();

		assertThat(user.post("/api/datasets", Map.of("name", "notes.docx", "sizeBytes", 10)))
			.hasStatus(HttpStatus.BAD_REQUEST)
			.bodyJson().hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("unsupported_type"));
	}

	@Test
	void fileOverTheLimitIsRejected() {
		Browser user = browser();

		assertThat(user.post("/api/datasets", Map.of("name", "big.csv", "sizeBytes", 2L * 1024 * 1024 * 1024)))
			.hasStatus(HttpStatus.BAD_REQUEST)
			.bodyJson().hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("file_too_large"));
	}

	@Test
	void confirmWithoutUploadIsRejected() throws Exception {
		Browser user = browser();
		Browser.Upload upload = user.create("customers.csv", CSV.length);

		assertThat(user.confirm(upload.datasetId()))
			.hasStatus(HttpStatus.BAD_REQUEST)
			.bodyJson().hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("upload_missing"));
	}

	@Test
	void uploadOfAnotherSizeThanDeclaredIsRejected() throws Exception {
		Browser user = browser();
		Browser.Upload upload = user.create("customers.csv", CSV.length);
		byte[] shorter = new byte[CSV.length - 1];

		assertThat(user.put(upload, shorter)).as("Garage rejects a body that does not match the signed size").isNotEqualTo(200);
		assertThat(user.confirm(upload.datasetId())).hasStatus(HttpStatus.BAD_REQUEST);
	}

	@Test
	void secondUploadWhileAJobIsActiveIsRejected() throws Exception {
		Browser user = browser();
		Browser.Upload first = user.create("first.csv", CSV.length);
		user.put(first, CSV);
		assertThat(user.confirm(first.datasetId())).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(user.post("/api/datasets", Map.of("name", "second.csv", "sizeBytes", CSV.length)))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson().hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("too_many_active_jobs"));
	}

	@Test
	void concurrentConfirmsOfTwoDatasetsLetOnlyOneJobStart() throws Exception {
		Browser user = browser();
		Browser.Upload first = user.create("first.csv", CSV.length);
		Browser.Upload second = user.create("second.csv", CSV.length);
		user.put(first, CSV);
		user.put(second, CSV);

		List<Integer> statuses = concurrently(() -> user.confirm(first.datasetId()), () -> user.confirm(second.datasetId()));

		assertThat(statuses).containsExactlyInAnyOrder(204, 409);
		assertThat(jobs.countByOwnerIdAndStatusIn(user.session.identityId(), JobStatus.ACTIVE)).isEqualTo(1);
	}

	@Test
	void concurrentConfirmsOfTheSameDatasetCreateOneJob() throws Exception {
		Browser user = browser();
		Browser.Upload upload = user.create("customers.csv", CSV.length);
		user.put(upload, CSV);

		List<Integer> statuses = concurrently(() -> user.confirm(upload.datasetId()), () -> user.confirm(upload.datasetId()));

		assertThat(statuses).containsExactlyInAnyOrder(204, 409);
		assertThat(jobs.countByOwnerIdAndStatusIn(user.session.identityId(), JobStatus.ACTIVE)).isEqualTo(1);
	}

	@Test
	void secondActiveJobForADatasetIsRejectedByTheDatabase() throws Exception {
		Browser user = browser();
		UUID datasetId = user.uploadAndConfirm("customers.csv", CSV);

		// Bypasses the Java checks: the partial unique index alone must refuse a second active job.
		assertThatThrownBy(() -> db.sql("""
				INSERT INTO job (id, dataset_id, owner_id, type, status, created_at)
				VALUES (?, ?, ?, 'PROFILE', 'QUEUED', now())""")
			.params(UUID.randomUUID(), datasetId, user.session.identityId())
			.update())
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("job_one_active_per_dataset");
	}

	/** Runs both requests at the same moment on two threads and returns their HTTP statuses. */
	private static List<Integer> concurrently(Supplier<MvcTestResult> a, Supplier<MvcTestResult> b) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
			List<Future<Integer>> results = new ArrayList<>();
			for (Supplier<MvcTestResult> request : List.of(a, b)) {
				results.add(threads.submit(() -> {
					start.await();
					return request.get().getResponse().getStatus();
				}));
			}
			start.countDown();
			List<Integer> statuses = new ArrayList<>();
			for (Future<Integer> result : results)
				statuses.add(result.get(30, TimeUnit.SECONDS));
			return statuses;
		}
	}

	@Test
	void anotherUsersDatasetIsNotFound() throws Exception {
		Browser owner = browser();
		Browser.Upload upload = owner.create("customers.csv", CSV.length);
		owner.put(upload, CSV);

		Browser other = browser();
		assertThat(other.confirm(upload.datasetId())).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(datasets.findById(upload.datasetId())).hasValueSatisfying(
				dataset -> assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.AWAITING_UPLOAD));
	}

	private Browser browser() {
		return new Browser(mvc, json, kratos.signIn(true));
	}

}
