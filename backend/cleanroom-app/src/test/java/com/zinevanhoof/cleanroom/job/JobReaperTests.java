package com.zinevanhoof.cleanroom.job;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The reaper on real Postgres. Assertions are on database state rather than on reap() counts, since
 * the scheduled reaper may handle a stale row first; the outcome is the same.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class JobReaperTests {

	@Autowired
	JobReaper reaper;

	@Autowired
	JdbcClient db;

	@Autowired
	DataSource dataSource;

	@Test
	void staleJobIsRequeuedForAnotherWorker() {
		Running job = runningJob(1, "5 minutes");

		reaper.reap();

		assertThat(job(job)).containsEntry("status", "QUEUED").containsEntry("claimed_by", null)
			.containsEntry("heartbeat_at", null).containsEntry("attempts", 1);
		assertThat(datasetStatus(job)).isEqualTo("UPLOADED");
	}

	@Test
	void staleJobOutOfAttemptsFailsWithItsDataset() {
		Running job = runningJob(3, "5 minutes");

		reaper.reap();

		assertThat(job(job)).containsEntry("status", "FAILED").containsEntry("message", JobReaper.STALE_MESSAGE);
		assertThat(job(job).get("finished_at")).isNotNull();
		assertThat(datasetStatus(job)).isEqualTo("FAILED");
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

	@Test
	void staleScanJobIsRequeuedWithItsScan() {
		Running job = runningScanJob(1);

		reaper.reap();

		assertThat(job(job)).containsEntry("status", "QUEUED").containsEntry("claimed_by", null)
			.containsEntry("scan_id", job.scanId());
		assertThat(db.sql("SELECT status FROM scan WHERE id = ?").param(job.scanId()).query(String.class).single())
			.isEqualTo("SCANNING");
	}

	@Test
	void staleScanJobOutOfAttemptsFailsItsScanButNotTheDataset() {
		Running job = runningScanJob(3);

		reaper.reap();

		assertThat(job(job)).containsEntry("status", "FAILED");
		assertThat(datasetStatus(job)).isEqualTo("AWAITING_REVIEW");
		assertThat(db.sql("SELECT * FROM scan WHERE id = ?").param(job.scanId()).query().singleRow())
			.containsEntry("status", "FAILED").containsEntry("message", JobReaper.STALE_MESSAGE);
	}

	@Test
	void staleApplyJobOutOfAttemptsFailsItsActionButNotTheDataset() {
		Running job = runningApplyJob(3);

		reaper.reap();

		assertThat(job(job)).containsEntry("status", "FAILED");
		assertThat(datasetStatus(job)).isEqualTo("AWAITING_REVIEW");
		assertThat(db.sql("SELECT * FROM action WHERE id = ?").param(job.actionId()).query().singleRow())
			.containsEntry("status", "FAILED").containsEntry("message", JobReaper.STALE_MESSAGE);
	}

	@Test
	void staleSetValueJobOutOfAttemptsMakesItsActionADraftAgain() {
		Running job = runningApplyJob(3, "SET_VALUE", """
				{"type":"SET_VALUE","parts":[],"newValue":{"kind":"NULL"}}""");

		reaper.reap();

		assertThat(job(job)).containsEntry("status", "FAILED");
		assertThat(db.sql("SELECT * FROM action WHERE id = ?").param(job.actionId()).query().singleRow())
			.containsEntry("status", "DRAFT").containsEntry("base_version", null)
			.containsEntry("message", JobReaper.STALE_MESSAGE);
	}

	/**
	 * @param scanId   the scan of a SCAN job
	 * @param actionId the action of an APPLY job
	 */
	record Running(UUID datasetId, UUID jobId, UUID scanId, UUID actionId) {

		Running(UUID datasetId, UUID jobId) {
			this(datasetId, jobId, null, null);
		}
	}

	/** A viewable dataset whose scan's SCAN job a worker claimed and then went silent on, 5 minutes ago. */
	private Running runningScanJob(int attempts) {
		UUID owner = UUID.randomUUID();
		UUID datasetId = viewableDataset(owner);
		UUID scanId = UUID.randomUUID();
		db.sql("""
				INSERT INTO scan (id, dataset_id, type, status, base_version, created_at, updated_at)
				VALUES (?, ?, 'DISGUISED_NULLS', 'SCANNING', 1, now(), now())""")
			.params(scanId, datasetId)
			.update();
		return new Running(datasetId, staleJob(datasetId, owner, attempts, "SCAN", null, scanId), scanId, null);
	}

	/** A viewable dataset whose action's APPLY job a worker claimed and then went silent on, 5 minutes ago. */
	private Running runningApplyJob(int attempts) {
		return runningApplyJob(attempts, "RESTORE", "{\"type\":\"RESTORE\",\"targetVersion\":1}");
	}

	private Running runningApplyJob(int attempts, String type, String params) {
		UUID owner = UUID.randomUUID();
		UUID datasetId = viewableDataset(owner);
		UUID actionId = UUID.randomUUID();
		db.sql("""
				INSERT INTO action (id, dataset_id, type, status, base_version, params, created_at, updated_at)
				VALUES (?, ?, ?, 'APPLYING', 2, cast(? AS jsonb), now(), now())""")
			.params(actionId, datasetId, type, params)
			.update();
		return new Running(datasetId, staleJob(datasetId, owner, attempts, "APPLY", actionId, null), null, actionId);
	}

	private UUID viewableDataset(UUID owner) {
		UUID datasetId = UUID.randomUUID();
		db.sql("""
				INSERT INTO dataset (id, owner_id, name, file_format, content_type, size_bytes, object_key, status,
				                     created_at, updated_at)
				VALUES (?, ?, 'file.csv', 'csv', 'text/csv', 10, 'key', 'AWAITING_REVIEW', now(), now())""")
			.params(datasetId, owner)
			.update();
		return datasetId;
	}

	private UUID staleJob(UUID datasetId, UUID owner, int attempts, String type, UUID actionId, UUID scanId) {
		UUID jobId = UUID.randomUUID();
		db.sql("""
				INSERT INTO job (id, dataset_id, owner_id, type, status, attempts, action_id, scan_id, claimed_by, heartbeat_at,
				                 created_at, started_at)
				VALUES (?, ?, ?, ?, 'RUNNING', ?, ?, ?, 'worker-1', now() - interval '5 minutes', now() - interval '1 hour',
				        now() - interval '1 hour')""")
			.params(jobId, datasetId, owner, type, attempts, actionId, scanId)
			.update();
		return jobId;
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
