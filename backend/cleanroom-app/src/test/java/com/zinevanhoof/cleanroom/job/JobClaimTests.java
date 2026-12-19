package com.zinevanhoof.cleanroom.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.config.WorkerProperties;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeSnapshot;
import com.zinevanhoof.cleanroom.job.JobHeartbeats.Heartbeat;
import com.zinevanhoof.cleanroom.job.JobClaims.Claim;
import com.zinevanhoof.cleanroom.profile.ProfileJobStore;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import com.zinevanhoof.cleanroom.version.ColumnShape;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A worker's claim on a job, against real Postgres: which job it takes, heartbeats, and writes after the claim was taken
 * away. The worker is off here, so the jobs these tests queue wait for them.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class JobClaimTests {

	@Autowired
	JobClaims jobs;

	@Autowired
	ProfileJobStore profileJobStore;

	@Autowired
	JdbcClient db;

	@Autowired
	DataSource dataSource;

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
	void claimNextTakesTheOldestQueuedJobWithItsDataset() {
		UUID older = queuedJob("2000-01-01T00:00:00Z");
		UUID newer = queuedJob("2000-01-02T00:00:00Z");

		Claim first = jobs.claimNext().orElseThrow();
		Claim second = jobs.claimNext().orElseThrow();

		assertThat(first.jobId()).isEqualTo(older);
		assertThat(first.type()).isEqualTo(JobType.PROFILE);
		assertThat(first.actionId()).isNull();
		assertThat(first.scanId()).isNull();
		// Loaded at the claim, so it is usable after its transaction.
		assertThat(first.dataset().getObjectKey()).isEqualTo("key");
		assertThat(second.jobId()).isEqualTo(newer);
		assertThat(job(older)).containsEntry("status", "RUNNING").containsEntry("claimed_by", first.worker());
	}

	@Test
	void claimNextSkipsAJobAnotherWorkerIsClaiming() throws Exception {
		UUID locked = queuedJob("2000-01-01T00:00:00Z");
		UUID free = queuedJob("2000-01-02T00:00:00Z");

		// Another worker is in the middle of claiming the older job.
		try (Connection other = dataSource.getConnection()) {
			other.setAutoCommit(false);
			try (PreparedStatement lock = other.prepareStatement("SELECT id FROM job WHERE id = ? FOR UPDATE")) {
				lock.setObject(1, locked);
				lock.executeQuery();
			}

			assertThat(jobs.claimNext()).map(Claim::jobId).contains(free);

			other.rollback();
		}
		assertThat(job(locked)).containsEntry("status", "QUEUED");
		// Out of the way of the other tests.
		assertThat(jobs.claim(locked)).isPresent();
	}

	@Test
	void workerWhoseJobWasReclaimedCannotWriteDone() {
		UUID jobId = queuedJob();
		Claim mine = jobs.claim(jobId).orElseThrow();
		reclaimByAnotherWorker(jobId);

		UUID profileId = UUID.randomUUID();
		ColumnProfile column = new ColumnProfile(profileId, mine.dataset().getId(), 0, 0, 1, 1,
				List.of(new ColumnShape(profileId, 0, "9", 1, 1, List.of("1"))));
		assertThatThrownBy(() -> profileJobStore.complete(mine, new LakeSnapshot(1, 0, 1),
				List.of(new LakeColumn(0, "id", "VARCHAR")), List.of(column)))
			.isInstanceOf(JobLostException.class);

		// Nothing of the stale worker's result was written.
		assertThat(job(jobId)).containsEntry("status", "RUNNING").containsEntry("claimed_by", "other-worker");
		assertThat(db.sql("SELECT status FROM dataset WHERE id = ?").param(mine.dataset().getId()).query(String.class).single())
			.isEqualTo("UPLOADED");
		assertThat(db.sql("SELECT count(*) FROM dataset_version WHERE dataset_id = ?").param(mine.dataset().getId())
			.query(Long.class).single()).isZero();
		assertThat(db.sql("SELECT count(*) FROM column_shape WHERE profile_id = ?").param(profileId)
			.query(Long.class).single()).isZero();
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
		JobHeartbeats heartbeats = new JobHeartbeats(jobs, new WorkerProperties(properties.enabled(),
				properties.concurrency(), properties.pollInterval(), properties.duckdb(),
				properties.shapes(), properties.disguisedNulls(), properties.detector(), null,
				Duration.ofMillis(100), properties.maxRunningPerUser()));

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
		return queuedJob(null);
	}

	/** @param createdAt when the job was queued (ISO-8601), or null for now */
	private UUID queuedJob(String createdAt) {
		UUID owner = UUID.randomUUID();
		UUID datasetId = UUID.randomUUID();
		UUID jobId = UUID.randomUUID();
		db.sql("""
				INSERT INTO dataset (id, owner_id, name, file_format, content_type, size_bytes, object_key, status, created_at, updated_at)
				VALUES (?, ?, 'file.csv', 'csv', 'text/csv', 10, 'key', 'UPLOADED', now(), now())""")
			.params(datasetId, owner)
			.update();
		db.sql("""
				INSERT INTO job (id, dataset_id, owner_id, type, status, created_at)
				VALUES (?, ?, ?, 'PROFILE', 'QUEUED', coalesce(cast(? AS timestamptz), now()))""")
			.params(jobId, datasetId, owner, createdAt)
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
