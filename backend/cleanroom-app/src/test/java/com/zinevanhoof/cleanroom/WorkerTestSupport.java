package com.zinevanhoof.cleanroom;

import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSessions;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import com.zinevanhoof.cleanroom.version.ColumnShape;
import com.zinevanhoof.cleanroom.version.ColumnShapeRepository;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.version.DatasetVersionRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * Queues work for the pipeline tests the way the web side does (dataset, action and QUEUED job rows; a QUEUED row is all
 * the worker needs to pick a job up), and reads results back (database rows, lake contents at a snapshot).
 */
public class WorkerTestSupport implements AutoCloseable {

	public static final Duration TIMEOUT = Duration.ofMinutes(2);

	/** How often {@link #awaitJob} looks at the job: a job takes about 0.1s, as long as Awaitility's default delay and interval. */
	private static final Duration POLL = Duration.ofMillis(10);

	private final JdbcClient db;

	private final DatasetVersionRepository versions;

	private final ColumnShapeRepository shapes;

	private final DuckDbSessions sessions;

	private final S3Client s3;

	public WorkerTestSupport(JdbcClient db, DatasetVersionRepository versions, ColumnShapeRepository shapes,
			DuckDbSessions sessions, GarageContainer garage) {
		this.db = db;
		this.versions = versions;
		this.shapes = shapes;
		this.sessions = sessions;
		this.s3 = S3Client.builder()
			.endpointOverride(URI.create(garage.s3Endpoint()))
			.region(Region.of("garage"))
			.credentialsProvider(StaticCredentialsProvider.create(
					AwsBasicCredentials.create(GarageContainer.ACCESS_KEY, GarageContainer.SECRET_KEY)))
			.forcePathStyle(true)
			// Garage does not accept the SDK's default flexible checksums.
			.requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
			.build();
	}

	public S3Client s3() {
		return s3;
	}

	@Override
	public void close() {
		s3.close();
	}

	public record Upload(UUID datasetId, UUID jobId, String objectKey) {
	}

	/**
	 * Puts the file in uploads and inserts an UPLOADED dataset with a QUEUED PROFILE job, as confirm does. The job is
	 * queued last, so the worker never sees it before its file.
	 */
	public Upload upload(String format, byte[] content) {
		Upload upload = insertDatasetRow(format, content.length);
		s3.putObject(put -> put.bucket("uploads").key(upload.objectKey()), RequestBody.fromBytes(content));
		insertProfileJob(upload);
		return upload;
	}

	/** {@link #upload} and waited for: the dataset is at version 1. */
	public Upload profiled(String format, byte[] content) {
		Upload upload = upload(format, content);
		awaitJob(upload.jobId(), "DONE");
		return upload;
	}

	/** An UPLOADED dataset with a QUEUED PROFILE job, but no file in uploads. */
	public Upload insertDataset(String format, long size) {
		Upload upload = insertDatasetRow(format, size);
		insertProfileJob(upload);
		return upload;
	}

	private Upload insertDatasetRow(String format, long size) {
		UUID owner = UUID.randomUUID();
		UUID datasetId = UUID.randomUUID();
		String key = owner + "/" + datasetId + "/original." + format;
		db.sql("""
				INSERT INTO dataset (id, owner_id, name, file_format, content_type, size_bytes, object_key, status, created_at, updated_at)
				VALUES (?, ?, ?, ?, 'application/octet-stream', ?, ?, 'UPLOADED', now(), now())""")
			.params(datasetId, owner, "file." + format, format, size, key)
			.update();
		return new Upload(datasetId, UUID.randomUUID(), key);
	}

	private void insertProfileJob(Upload upload) {
		db.sql("""
				INSERT INTO job (id, dataset_id, owner_id, type, status, created_at)
				SELECT ?, id, owner_id, 'PROFILE', 'QUEUED', now() FROM dataset WHERE id = ?""")
			.params(upload.jobId(), upload.datasetId())
			.update();
	}

	public record Started(UUID datasetId, UUID actionId, UUID jobId) {
	}

	public record Scanning(UUID datasetId, UUID scanId, UUID jobId) {
	}

	/**
	 * Inserts an action being applied to the dataset's current version, then its QUEUED APPLY job, as the web side
	 * does; e.g. SET_VALUE with parts and a value or RESTORE with a target version.
	 *
	 * @param params the action's params as JSON
	 */
	public Started apply(UUID datasetId, String type, String params) {
		int current = db.sql("""
				SELECT v.number FROM dataset d JOIN dataset_version v ON v.id = d.current_version_id WHERE d.id = ?""")
			.param(datasetId).query(Integer.class).single();
		return applyOn(datasetId, current, type, params);
	}

	/**
	 * {@link #apply} as if it was applied to {@code baseVersion}, e.g. queued behind another action that makes a
	 * version first.
	 */
	public Started applyOn(UUID datasetId, int baseVersion, String type, String params) {
		UUID actionId = UUID.randomUUID();
		UUID jobId = UUID.randomUUID();
		db.sql("""
				INSERT INTO action (id, dataset_id, type, status, base_version, params, created_at, updated_at)
				VALUES (?, ?, ?, 'APPLYING', ?, cast(? AS jsonb), now(), now())""")
			.params(actionId, datasetId, type, baseVersion, params)
			.update();
		db.sql("""
				INSERT INTO job (id, dataset_id, owner_id, type, status, action_id, created_at)
				SELECT ?, id, owner_id, 'APPLY', 'QUEUED', ?, now() FROM dataset WHERE id = ?""")
			.params(jobId, actionId, datasetId)
			.update();
		return new Started(datasetId, actionId, jobId);
	}

	/** A DISGUISED_NULLS scan of every column, with its QUEUED SCAN job (which picks the version it looks at). */
	public Scanning scan(UUID datasetId) {
		return scan(datasetId, null);
	}

	/** @param scope the positions of the columns to look at as JSON (e.g. {@code [1]}), or null for every column */
	public Scanning scan(UUID datasetId, String scope) {
		UUID scanId = UUID.randomUUID();
		UUID jobId = UUID.randomUUID();
		db.sql("""
				INSERT INTO scan (id, dataset_id, type, status, scope, created_at, updated_at)
				VALUES (?, ?, 'DISGUISED_NULLS', 'SCANNING', cast(? AS jsonb), now(), now())""")
			.params(scanId, datasetId, scope)
			.update();
		db.sql("""
				INSERT INTO job (id, dataset_id, owner_id, type, status, scan_id, created_at)
				SELECT ?, id, owner_id, 'SCAN', 'QUEUED', ?, now() FROM dataset WHERE id = ?""")
			.params(jobId, scanId, datasetId)
			.update();
		return new Scanning(datasetId, scanId, jobId);
	}

	/**
	 * Waits until the job has {@code status}. A job that ends (DONE or FAILED) with the other status fails the test at
	 * once, with the job's message, instead of after the whole timeout.
	 */
	public void awaitJob(UUID jobId, String status) {
		await().atMost(TIMEOUT).pollDelay(Duration.ZERO).pollInterval(POLL).until(() -> {
			Map<String, Object> job = job(jobId);
			Object current = job.get("status");
			if (status.equals(current))
				return true;
			if ("DONE".equals(current) || "FAILED".equals(current))
				throw new AssertionError("Job %s ended %s, not %s: %s".formatted(jobId, current, status, job.get("message")));
			return false;
		});
	}

	public Map<String, Object> job(UUID jobId) {
		return db.sql("SELECT * FROM job WHERE id = ?").param(jobId).query().singleRow();
	}

	/** The dataset's row, with its current version's number and snapshot (null before version 1). */
	public Map<String, Object> dataset(UUID datasetId) {
		return db.sql("""
				SELECT d.*, v.number AS current_version, v.snapshot_id
				FROM dataset d LEFT JOIN dataset_version v ON v.id = d.current_version_id WHERE d.id = ?""").param(datasetId).query().singleRow();
	}

	public Map<String, Object> action(UUID actionId) {
		return db.sql("SELECT * FROM action WHERE id = ?").param(actionId).query().singleRow();
	}

	public Map<String, Object> scanRow(UUID scanId) {
		return db.sql("SELECT * FROM scan WHERE id = ?").param(scanId).query().singleRow();
	}

	public List<Map<String, Object>> versions(UUID datasetId) {
		return db.sql("SELECT * FROM dataset_version WHERE dataset_id = ? ORDER BY number").param(datasetId).query().listOfRows();
	}

	/** One version's profiles by column name, in column order. */
	public Map<String, ColumnProfile> profiles(UUID datasetId, int version) {
		DatasetVersion found = versions.getWithProfiles(datasetId, version);
		Map<String, ColumnProfile> profiles = new LinkedHashMap<>();
		found.getColumns().forEach(column -> profiles.put(column.name(), found.getProfiles().get(column.position())));
		return profiles;
	}

	/** One version's stored shapes by column name, in column order, each column's most common first. */
	public Map<String, List<ColumnShape>> shapes(UUID datasetId, int version) {
		Map<String, List<ColumnShape>> shapes = new LinkedHashMap<>();
		profiles(datasetId, version).forEach((name, profile) -> shapes.put(name, this.shapes.page(profile.getId(), 0, Integer.MAX_VALUE)));
		return shapes;
	}

	/** One version's column types by name, in column order. */
	public Map<String, String> types(UUID datasetId, int version) {
		Map<String, String> types = new LinkedHashMap<>();
		versions.getWithProfiles(datasetId, version).getColumns().forEach(column -> types.put(column.name(), column.type()));
		return types;
	}

	/** How many snapshots the lake has (every commit makes one), from its catalog in Postgres. */
	public long lakeSnapshots() {
		return db.sql("SELECT count(*) FROM ducklake.ducklake_snapshot").query(Long.class).single();
	}

	/** One column of the lake table at a snapshot, in row order (nulls as null). */
	public List<String> lakeColumn(UUID datasetId, long snapshotId, String column) throws Exception {
		LakeTable table = LakeTable.of(datasetId);
		List<String> values = new ArrayList<>();
		try (DuckDbSession session = sessions.open();
				PreparedStatement statement = session.connection().prepareStatement("SELECT CAST(%s AS VARCHAR) FROM %s ORDER BY rowid"
					.formatted(com.zinevanhoof.cleanroom.lake.Sql.identifier(column), table.sqlAt(snapshotId)));
				ResultSet result = statement.executeQuery()) {
			while (result.next())
				values.add(result.getString(1));
		}
		return values;
	}

	/** A column's values at a snapshot by rowid, in rowid order. */
	public Map<Long, String> lakeColumnByRowId(UUID datasetId, long snapshotId, String column) throws Exception {
		LakeTable table = LakeTable.of(datasetId);
		Map<Long, String> values = new LinkedHashMap<>();
		try (DuckDbSession session = sessions.open();
				PreparedStatement statement = session.connection().prepareStatement("SELECT rowid, CAST(%s AS VARCHAR) FROM %s ORDER BY rowid"
					.formatted(com.zinevanhoof.cleanroom.lake.Sql.identifier(column), table.sqlAt(snapshotId)));
				ResultSet result = statement.executeQuery()) {
			while (result.next())
				values.put(result.getLong(1), result.getString(2));
		}
		return values;
	}

	public static byte[] fixture(String name) throws Exception {
		return Files.readAllBytes(Path.of(WorkerTestSupport.class.getResource("/fixtures/" + name).toURI()));
	}

}
