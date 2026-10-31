package com.zinevanhoof.cleanroom.worker.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.zinevanhoof.cleanroom.shared.messages.DatasetUploaded;
import com.zinevanhoof.cleanroom.shared.messages.Jobs;
import com.zinevanhoof.cleanroom.worker.GarageContainer;
import com.zinevanhoof.cleanroom.worker.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfile;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfile.ValueCluster;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfile.Variant;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfileRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.jdbc.core.simple.JdbcClient;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * The whole PROFILE path on real Postgres, RabbitMQ and Garage: a DatasetUploaded message → claim → load into
 * DuckLake (catalog in Postgres, parquet in the lake bucket) → profile → rows in column_profile.
 */
@SpringBootTest(properties = "spring.ai.openai.api-key=test-dummy-key")
@Import(TestcontainersConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProfilePipelineTests {

	private static final Duration TIMEOUT = Duration.ofMinutes(2);

	@Autowired
	RabbitTemplate rabbit;

	@Autowired
	AmqpAdmin amqpAdmin;

	@Autowired
	JdbcClient db;

	@Autowired
	ColumnProfileRepository profiles;

	@Autowired
	GarageContainer garage;

	private S3Client s3;

	@BeforeAll
	void s3Client() {
		s3 = S3Client.builder()
			.endpointOverride(URI.create(garage.s3Endpoint()))
			.region(Region.of("garage"))
			.credentialsProvider(StaticCredentialsProvider.create(
					AwsBasicCredentials.create(GarageContainer.ACCESS_KEY, GarageContainer.SECRET_KEY)))
			.forcePathStyle(true)
			// Garage does not accept the SDK's default flexible checksums.
			.requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
			.build();
	}

	@AfterAll
	void closeS3Client() {
		s3.close();
	}

	@BeforeEach
	void emptyDeadLetterQueue() {
		amqpAdmin.purgeQueue(Jobs.PROFILE_DEAD_LETTER_QUEUE);
	}

	@Test
	void messyCustomersCsvIsLoadedIntoTheLakeAndProfiled() throws Exception {
		Upload upload = upload("csv", Files.readAllBytes(fixture("customers.csv")));

		publish(upload);
		awaitJob(upload, "DONE");

		Map<String, Object> dataset = dataset(upload);
		assertThat(dataset).containsEntry("status", "AWAITING_REVIEW");
		String lakeTable = "main.ds_" + upload.datasetId().toString().replace("-", "");
		assertThat(dataset).containsEntry("lake_table", lakeTable);
		assertThat((Long) dataset.get("lake_snapshot_id")).isPositive();
		assertThat(job(upload)).containsEntry("progress", 100).containsEntry("attempts", 1);
		assertThat(job(upload).get("claimed_by")).asString().isNotBlank();
		assertThat(job(upload).get("heartbeat_at")).isNotNull();

		// DuckLake: catalog in the ducklake schema, data as parquet in the lake bucket.
		assertThat(db.sql("SELECT table_name FROM ducklake.ducklake_table WHERE end_snapshot IS NULL").query(String.class).list())
			.contains(lakeTable.substring("main.".length()));
		assertThat(s3.listObjectsV2(list -> list.bucket("lake")).contents())
			.anySatisfy(object -> assertThat(object.key()).contains(lakeTable.substring("main.".length())).endsWith(".parquet"));

		Map<String, ColumnProfile> columns = columns(upload);
		assertThat(columns.keySet()).containsExactly("id", "first_name", "last_name", "email", "signup_date", "last_login",
				"age", "balance", "is_active", "country");
		assertThat(columns.values()).allSatisfy(column -> assertThat(column.getRowCount()).isEqualTo(200));

		// Expected numbers follow from how the fixture was generated (see the column comments).
		// Every value fits INTEGER, BIGINT, HUGEINT, DECIMAL and DOUBLE: the tie goes to the most specific.
		assertColumn(columns.get("id"), 0, 0, 200, "INTEGER",
				Map.of("integer", 200L, "bigint", 200L, "decimal", 200L, "double", 200L, "boolean", 1L));
		// 4 missing names; plain text.
		assertColumn(columns.get("first_name"), 4, 0, 15, "VARCHAR", Map.of("integer", 0L, "varchar", 196L));
		// 8 missing; 16 written as dd/mm/yyyy, so 176 of 192 are dates. No threshold: DATE wins the tie with TIMESTAMP.
		assertColumn(columns.get("signup_date"), 8, 0, 192, "DATE", Map.of("date", 176L, "timestamp", 176L));
		// Every third login is blank; the rest are timestamps (with a time, so not dates).
		assertColumn(columns.get("last_login"), 66, 0, 134, "TIMESTAMP", Map.of("timestamp", 134L, "date", 0L));
		// 4 missing, 9 "n/a": 187 of 196 integers.
		assertColumn(columns.get("age"), 4, 0, 58, "INTEGER", Map.of("integer", 187L, "decimal", 187L, "varchar", 9L));
		// 3 of 200 written as "€12,50". Two decimals each, so never integers; plain notation, so DECIMAL over DOUBLE.
		assertColumn(columns.get("balance"), 0, 0, 198, "DECIMAL", Map.of("decimal", 197L, "double", 197L, "integer", 0L));
		// true/false/yes/no/1/0/TRUE/f plus 2 "unknown".
		assertColumn(columns.get("is_active"), 0, 0, 9, "BOOLEAN", Map.of("boolean", 198L, "integer", 49L));
		// 6 missing, 4 whitespace-only.
		assertColumn(columns.get("country"), 6, 4, 13, "VARCHAR", Map.of());

		assertThat(columns.get("country").getSampleValues()).containsExactly("France", "Germany", "Belgium", "Netherlands", "belgium");
		assertThat(columns.get("country").getValueClusters()).extracting(ValueCluster::canonical, ValueCluster::totalCount)
			.containsExactly(
					org.assertj.core.groups.Tuple.tuple("Belgium", 55L),
					org.assertj.core.groups.Tuple.tuple("Germany", 50L),
					org.assertj.core.groups.Tuple.tuple("Netherlands", 35L));
		ValueCluster belgium = columns.get("country").getValueClusters().getFirst();
		assertThat(belgium.variants()).extracting(Variant::value)
			.containsExactlyInAnyOrder("Belgium", "belgium", " Belgium ", "Belgie", "België");
		assertThat(belgium.variants()).filteredOn(variant -> variant.value().equals("Belgie"))
			.singleElement().satisfies(variant -> assertThat(variant.similarity()).isBetween(0.9, 1.0));
		// Codes are not names: BE stays on its own, so it is in no cluster.
		assertThat(columns.get("country").getValueClusters()).flatExtracting(ValueCluster::variants).extracting(Variant::value)
			.doesNotContain("BE", "NL", "France");
		// Unique-ish columns are not clustered.
		assertThat(columns.get("email").getValueClusters()).isEmpty();
	}

	@Test
	void edgeCases() throws Exception {
		Upload upload = upload("csv", Files.readAllBytes(fixture("edge-cases.csv")));

		publish(upload);
		awaitJob(upload, "DONE");

		Map<String, ColumnProfile> columns = columns(upload);
		// Headers with quotes and spaces survive as column names (and are quoted in every query).
		assertThat(columns.keySet()).containsExactly("weird \"quoted\" name", "with space", "all_null", "ninety_eight");
		assertColumn(columns.get("with space"), 0, 0, 50, "INTEGER", Map.of("integer", 50L));
		assertColumn(columns.get("all_null"), 50, 0, 0, "VARCHAR", Map.of("integer", 0L));
		assertThat(columns.get("all_null").getSampleValues()).isEmpty();
		// 49 of 50 values are integers.
		assertColumn(columns.get("ninety_eight"), 0, 0, 50, "INTEGER", Map.of("integer", 49L));
	}

	@Test
	void everyCandidateTypeIsDetected() throws Exception {
		Upload upload = upload("csv", Files.readAllBytes(fixture("types.csv")));

		publish(upload);
		awaitJob(upload, "DONE");

		Map<String, ColumnProfile> columns = columns(upload);
		assertColumn(columns.get("bigint"), 0, 0, 3, "BIGINT", Map.of("integer", 1L, "bigint", 3L));
		assertColumn(columns.get("hugeint"), 0, 0, 3, "HUGEINT", Map.of("bigint", 2L, "hugeint", 3L));
		// Exponents and inf are not plain decimals, and inf is no date.
		assertColumn(columns.get("double"), 0, 0, 3, "DOUBLE", Map.of("decimal", 0L, "double", 3L, "date", 0L));
		assertColumn(columns.get("time"), 0, 0, 3, "TIME", Map.of("time", 3L, "timestamp", 0L));
		// Z, an offset and a zone name; none of them pass as a plain TIMESTAMP.
		assertColumn(columns.get("timestamptz"), 0, 0, 3, "TIMESTAMPTZ", Map.of("timestamptz", 3L, "timestamp", 0L));
		assertColumn(columns.get("interval"), 0, 0, 3, "INTERVAL", Map.of("interval", 3L));
		assertColumn(columns.get("uuid"), 0, 0, 3, "UUID", Map.of("uuid", 3L));
		assertColumn(columns.get("json"), 0, 0, 3, "JSON", Map.of("json", 3L));
		// One number among words: most values are text, so the column stays VARCHAR.
		assertColumn(columns.get("mostly_text"), 0, 0, 3, "VARCHAR", Map.of("integer", 1L, "varchar", 2L));
	}

	@Test
	void parquetIsProfiledAsText(@TempDir Path dir) throws Exception {
		Path parquet = dir.resolve("measurements.parquet");
		try (Connection duckdb = DriverManager.getConnection("jdbc:duckdb:"); Statement statement = duckdb.createStatement()) {
			statement.execute("COPY (SELECT range AS n, 'item ' || range AS label, DATE '2024-01-01' + range::INT AS day "
					+ "FROM range(20)) TO '" + parquet + "' (FORMAT parquet)");
		}
		Upload upload = upload("parquet", Files.readAllBytes(parquet));

		publish(upload);
		awaitJob(upload, "DONE");

		Map<String, ColumnProfile> columns = columns(upload);
		assertThat(columns.get("n").getDetectedType()).isEqualTo("INTEGER");
		assertThat(columns.get("label").getDetectedType()).isEqualTo("VARCHAR");
		assertThat(columns.get("day").getDetectedType()).isEqualTo("DATE");
	}

	@Test
	void newlineDelimitedJsonIsProfiled() throws Exception {
		Upload upload = upload("ndjson", Files.readAllBytes(fixture("orders.ndjson")));

		publish(upload);
		awaitJob(upload, "DONE");

		Map<String, ColumnProfile> columns = columns(upload);
		assertThat(columns.get("order_id").getDetectedType()).isEqualTo("INTEGER");
		assertThat(columns.get("paid").getDetectedType()).isEqualTo("BOOLEAN");
		assertThat(columns.get("amount").getDetectedType()).isEqualTo("DECIMAL");
	}

	@Test
	void redeliveredMessageIsSkipped() throws Exception {
		Upload upload = upload("csv", Files.readAllBytes(fixture("edge-cases.csv")));
		publish(upload);
		awaitJob(upload, "DONE");

		publish(upload);
		// One consumer with prefetch 1 handles messages in order, so once a later job is done the duplicate was seen.
		Upload later = upload("csv", Files.readAllBytes(fixture("edge-cases.csv")));
		publish(later);
		awaitJob(later, "DONE");

		assertThat(job(upload)).containsEntry("status", "DONE").containsEntry("attempts", 1);
		assertThat(profiles.findByDatasetIdOrderByPosition(upload.datasetId())).hasSize(4);
		assertThat(rabbit.receive(Jobs.PROFILE_DEAD_LETTER_QUEUE)).isNull();
	}

	@Test
	void requeuedJobIsRunAgainEvenThoughItsLakeTableExists() throws Exception {
		Upload upload = upload("csv", Files.readAllBytes(fixture("edge-cases.csv")));
		publish(upload);
		awaitJob(upload, "DONE");

		// As if the first worker crashed after loading the lake table and the API's reaper requeued the job.
		db.sql("DELETE FROM column_profile WHERE dataset_id = ?").param(upload.datasetId()).update();
		db.sql("UPDATE dataset SET status = 'UPLOADED' WHERE id = ?").param(upload.datasetId()).update();
		db.sql("UPDATE job SET status = 'QUEUED', claimed_by = NULL WHERE id = ?").param(upload.jobId()).update();
		publish(upload);

		await().atMost(TIMEOUT).until(() -> "DONE".equals(job(upload).get("status")) && (int) job(upload).get("attempts") == 2);
		assertThat(dataset(upload)).containsEntry("status", "AWAITING_REVIEW");
		assertThat(profiles.findByDatasetIdOrderByPosition(upload.datasetId())).hasSize(4);
	}

	@Test
	void missingFileFailsTheJobAndDeadLettersTheMessage() {
		Upload upload = insert("csv", 10);

		publish(upload);
		awaitJob(upload, "FAILED");

		assertThat(dataset(upload)).containsEntry("status", "FAILED");
		assertThat((String) job(upload).get("message")).isNotBlank();
		Object dead = rabbit.receiveAndConvert(Jobs.PROFILE_DEAD_LETTER_QUEUE, 10_000,
				ParameterizedTypeReference.forType(DatasetUploaded.class));
		assertThat(dead).isEqualTo(new DatasetUploaded(upload.datasetId(), upload.jobId()));
	}

	record Upload(UUID datasetId, UUID jobId, String objectKey) {
	}

	/** Inserts an UPLOADED dataset with a QUEUED job, as the API's confirm does, and puts the file in uploads. */
	private Upload upload(String format, byte[] content) {
		Upload upload = insert(format, content.length);
		s3.putObject(put -> put.bucket("uploads").key(upload.objectKey()), RequestBody.fromBytes(content));
		return upload;
	}

	private Upload insert(String format, long size) {
		UUID owner = UUID.randomUUID();
		UUID datasetId = UUID.randomUUID();
		UUID jobId = UUID.randomUUID();
		String key = owner + "/" + datasetId + "/original." + format;
		db.sql("""
				INSERT INTO dataset (id, owner_id, name, file_format, content_type, size_bytes, object_key, status, created_at, updated_at)
				VALUES (?, ?, ?, ?, 'application/octet-stream', ?, ?, 'UPLOADED', now(), now())""")
			.params(datasetId, owner, "file." + format, format, size, key)
			.update();
		db.sql("INSERT INTO job (id, dataset_id, owner_id, type, status, created_at) VALUES (?, ?, ?, 'PROFILE', 'QUEUED', now())")
			.params(jobId, datasetId, owner)
			.update();
		return new Upload(datasetId, jobId, key);
	}

	private void publish(Upload upload) {
		rabbit.convertAndSend(Jobs.EXCHANGE, Jobs.PROFILE, new DatasetUploaded(upload.datasetId(), upload.jobId()));
	}

	private void awaitJob(Upload upload, String status) {
		await().atMost(TIMEOUT).until(() -> status.equals(job(upload).get("status")));
	}

	private Map<String, Object> job(Upload upload) {
		return db.sql("SELECT * FROM job WHERE id = ?").param(upload.jobId()).query().singleRow();
	}

	private Map<String, Object> dataset(Upload upload) {
		return db.sql("SELECT * FROM dataset WHERE id = ?").param(upload.datasetId()).query().singleRow();
	}

	private Map<String, ColumnProfile> columns(Upload upload) {
		List<ColumnProfile> columns = profiles.findByDatasetIdOrderByPosition(upload.datasetId());
		return columns.stream().collect(Collectors.toMap(ColumnProfile::getName, Function.identity(),
				(a, b) -> a, java.util.LinkedHashMap::new));
	}

	private static void assertColumn(ColumnProfile column, long nulls, long empty, long distinct, String type,
			Map<String, Long> castCounts) {
		assertThat(column.getNullCount()).as("%s nulls", column.getName()).isEqualTo(nulls);
		assertThat(column.getEmptyCount()).as("%s empty", column.getName()).isEqualTo(empty);
		assertThat(column.getDistinctCount()).as("%s distinct", column.getName()).isEqualTo(distinct);
		assertThat(column.getDetectedType()).as("%s type", column.getName()).isEqualTo(type);
		assertThat(column.getCastCounts()).as("%s casts", column.getName()).containsAllEntriesOf(castCounts);
	}

	private static Path fixture(String name) throws Exception {
		return Path.of(ProfilePipelineTests.class.getResource("/fixtures/" + name).toURI());
	}

}
