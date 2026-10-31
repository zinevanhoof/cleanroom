package com.zinevanhoof.cleanroom.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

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
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The reaper on real Postgres and RabbitMQ. Assertions are on database state rather than on reap() counts, since
 * the scheduled reaper may handle a stale row first; the outcome is the same.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class JobReaperTests {

	private static final String TEST_QUEUE = "test.reaper-requeues";

	@Autowired
	JobReaper reaper;

	@Autowired
	JdbcClient db;

	@Autowired
	DataSource dataSource;

	@Autowired
	AmqpAdmin amqpAdmin;

	@Autowired
	RabbitTemplate rabbit;

	@BeforeEach
	void bindTestQueue() {
		amqpAdmin.declareQueue(new Queue(TEST_QUEUE));
		amqpAdmin.declareBinding(BindingBuilder.bind(new Queue(TEST_QUEUE)).to(new DirectExchange(Jobs.EXCHANGE)).with(Jobs.PROFILE));
		amqpAdmin.purgeQueue(TEST_QUEUE);
	}

	@Test
	void staleJobIsRequeuedAndItsEventSentAgain() {
		Running job = runningJob(1, "5 minutes");

		reaper.reap();

		assertThat(job(job)).containsEntry("status", "QUEUED").containsEntry("claimed_by", null)
			.containsEntry("heartbeat_at", null).containsEntry("attempts", 1);
		assertThat(datasetStatus(job)).isEqualTo("UPLOADED");
		// Published through the outbox, so it reaches RabbitMQ after the reaper's transaction commits.
		Object message = rabbit.receiveAndConvert(TEST_QUEUE, 10_000, ParameterizedTypeReference.forType(DatasetUploaded.class));
		assertThat(message).isEqualTo(new DatasetUploaded(job.datasetId(), job.jobId()));
	}

	@Test
	void staleJobOutOfAttemptsFailsWithItsDataset() {
		Running job = runningJob(3, "5 minutes");

		reaper.reap();

		assertThat(job(job)).containsEntry("status", "FAILED").containsEntry("message", JobReaper.STALE_MESSAGE);
		assertThat(job(job).get("finished_at")).isNotNull();
		assertThat(datasetStatus(job)).isEqualTo("FAILED");
		assertThat(rabbit.receive(TEST_QUEUE, 1_000)).isNull();
	}

	@Test
	void jobWithARecentHeartbeatIsLeftAlone() {
		Running job = runningJob(1, "10 seconds");

		reaper.reap();

		assertThat(job(job)).containsEntry("status", "RUNNING").containsEntry("claimed_by", "worker-1");
	}

	@Test
	void jobLockedByAnotherReaperIsSkipped() throws Exception {
		Running job = runningJob(1, "5 minutes");

		// Another API instance's reaper holds the row.
		try (Connection other = dataSource.getConnection()) {
			other.setAutoCommit(false);
			try (PreparedStatement lock = other.prepareStatement("SELECT id FROM job WHERE id = ? FOR UPDATE")) {
				lock.setObject(1, job.jobId());
				lock.executeQuery();
			}

			reaper.reap();
			assertThat(job(job)).containsEntry("status", "RUNNING");

			other.rollback();
		}

		reaper.reap();
		assertThat(job(job)).containsEntry("status", "QUEUED");
	}

	record Running(UUID datasetId, UUID jobId) {
	}

	/** A dataset whose PROFILE job a worker claimed, with its last heartbeat {@code silentFor} ago. */
	private Running runningJob(int attempts, String silentFor) {
		UUID owner = UUID.randomUUID();
		UUID datasetId = UUID.randomUUID();
		UUID jobId = UUID.randomUUID();
		db.sql("""
				INSERT INTO dataset (id, owner_id, name, file_format, content_type, size_bytes, object_key, status, created_at, updated_at)
				VALUES (?, ?, 'file.csv', 'csv', 'text/csv', 10, 'key', 'UPLOADED', now(), now())""")
			.params(datasetId, owner)
			.update();
		db.sql("""
				INSERT INTO job (id, dataset_id, owner_id, type, status, attempts, claimed_by, heartbeat_at, created_at, started_at)
				VALUES (?, ?, ?, 'PROFILE', 'RUNNING', ?, 'worker-1', now() - cast(? AS interval), now() - interval '1 hour', now() - interval '1 hour')""")
			.params(jobId, datasetId, owner, attempts, silentFor)
			.update();
		return new Running(datasetId, jobId);
	}

	private Map<String, Object> job(Running job) {
		return db.sql("SELECT * FROM job WHERE id = ?").param(job.jobId()).query().singleRow();
	}

	private String datasetStatus(Running job) {
		return db.sql("SELECT status FROM dataset WHERE id = ?").param(job.datasetId()).query(String.class).single();
	}

}
