package com.zinevanhoof.cleanroom.worker.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.zinevanhoof.cleanroom.worker.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.worker.config.WorkerProperties;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfile;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfileRepository;
import com.zinevanhoof.cleanroom.worker.profile.DatasetIngestor.LakeTable;
import com.zinevanhoof.cleanroom.worker.profile.JobHeartbeats.Heartbeat;
import com.zinevanhoof.cleanroom.worker.profile.JobStore.Claim;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** A worker's claim on a job, against real Postgres: heartbeats, and writes after the claim was taken away. */
@SpringBootTest(properties = "spring.ai.openai.api-key=test-dummy-key")
@Import(TestcontainersConfiguration.class)
class JobClaimTests {

	@Autowired
	JobStore jobs;

	@Autowired
	JdbcClient db;

	@Autowired
	ColumnProfileRepository profiles;

	@Autowired
	WorkerProperties properties;

	@Test
	void claimRecordsTheWorkerAndAHeartbeat() {
		UUID jobId = queuedJob();

		Claim claim = jobs.claim(jobId).orElseThrow();

		assertThat(job(jobId)).containsEntry("status", "RUNNING").containsEntry("attempts", 1)
			.containsEntry("claimed_by", claim.worker());
		assertThat(job(jobId).get("heartbeat_at")).isNotNull();
		assertThat(jobs.claim(jobId)).as("a second claim").isEmpty();
	}

	@Test
	void workerWhoseJobWasReclaimedCannotWriteDone() {
		UUID jobId = queuedJob();
		Claim mine = jobs.claim(jobId).orElseThrow();
		reclaimByAnotherWorker(jobId);

		ColumnProfile column = new ColumnProfile(mine.dataset().getId(), 0, "id", 1, 0, 0, 1, List.of("1"),
				Map.of("integer", 1L), "INTEGER", List.of());
		assertThatThrownBy(() -> jobs.complete(mine, new LakeTable("main", "ds_x", 1), List.of(column)))
			.isInstanceOf(JobLostException.class);

		// Nothing of the stale worker's result was written.
		assertThat(job(jobId)).containsEntry("status", "RUNNING").containsEntry("claimed_by", "other-worker");
		assertThat(db.sql("SELECT status FROM dataset WHERE id = ?").param(mine.dataset().getId()).query(String.class).single())
			.isEqualTo("UPLOADED");
		assertThat(profiles.findByDatasetIdOrderByPosition(mine.dataset().getId())).isEmpty();
	}

	@Test
	void workerWhoseJobWasReclaimedCannotWriteProgressFailureOrHeartbeats() {
		UUID jobId = queuedJob();
		Claim mine = jobs.claim(jobId).orElseThrow();
		reclaimByAnotherWorker(jobId);

		assertThatThrownBy(() -> jobs.progress(mine, 50, "halfway")).isInstanceOf(JobLostException.class);
		assertThat(jobs.fail(mine, "boom")).isFalse();
		assertThat(jobs.heartbeat(mine)).isFalse();
		assertThat(job(jobId)).containsEntry("status", "RUNNING").containsEntry("progress", 0);
		assertThat(db.sql("SELECT status FROM dataset WHERE id = ?").param(mine.dataset().getId()).query(String.class).single())
			.isEqualTo("UPLOADED");
	}

	@Test
	void heartbeatsAdvanceWhileTheJobRunsAndStopAfterwards() {
		UUID jobId = queuedJob();
		Claim claim = jobs.claim(jobId).orElseThrow();
		OffsetDateTime claimedAt = heartbeat(jobId);
		JobHeartbeats heartbeats = new JobHeartbeats(jobs, new WorkerProperties(properties.duckdb(),
				properties.clustering(), null, Duration.ofMillis(100)));

		try (Heartbeat heartbeat = heartbeats.start(claim)) {
			await().atMost(Duration.ofSeconds(5)).until(() -> heartbeat(jobId).isAfter(claimedAt));
		}
		OffsetDateTime last = heartbeat(jobId);
		await().pollDelay(Duration.ofMillis(500)).until(() -> true);
		assertThat(heartbeat(jobId)).isEqualTo(last);
		heartbeats.shutdown();
	}

	/** What the API's reaper and another worker do to an abandoned job: requeue it, then claim it. */
	private void reclaimByAnotherWorker(UUID jobId) {
		db.sql("UPDATE job SET status = 'QUEUED', claimed_by = NULL WHERE id = ?").param(jobId).update();
		db.sql("UPDATE job SET status = 'RUNNING', claimed_by = 'other-worker', attempts = attempts + 1 WHERE id = ?")
			.param(jobId).update();
	}

	private UUID queuedJob() {
		UUID owner = UUID.randomUUID();
		UUID datasetId = UUID.randomUUID();
		UUID jobId = UUID.randomUUID();
		db.sql("""
				INSERT INTO dataset (id, owner_id, name, file_format, content_type, size_bytes, object_key, status, created_at, updated_at)
				VALUES (?, ?, 'file.csv', 'csv', 'text/csv', 10, 'key', 'UPLOADED', now(), now())""")
			.params(datasetId, owner)
			.update();
		db.sql("INSERT INTO job (id, dataset_id, owner_id, type, status, created_at) VALUES (?, ?, ?, 'PROFILE', 'QUEUED', now())")
			.params(jobId, datasetId, owner)
			.update();
		return jobId;
	}

	private Map<String, Object> job(UUID jobId) {
		return db.sql("SELECT * FROM job WHERE id = ?").param(jobId).query().singleRow();
	}

	private OffsetDateTime heartbeat(UUID jobId) {
		return db.sql("SELECT heartbeat_at FROM job WHERE id = ?").param(jobId).query(OffsetDateTime.class).single();
	}

}
