package com.zinevanhoof.cleanroom.profile;

import static com.zinevanhoof.cleanroom.WorkerTestSupport.TIMEOUT;
import static com.zinevanhoof.cleanroom.WorkerTestSupport.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;

import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.WorkerTestSupport;
import com.zinevanhoof.cleanroom.WorkerTestSupport.Upload;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import com.zinevanhoof.cleanroom.version.ColumnProfile.Shape;
import com.zinevanhoof.cleanroom.version.ColumnProfile.ValueCluster;
import com.zinevanhoof.cleanroom.version.ColumnProfile.Variant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The whole PROFILE path on real Postgres and Garage: a QUEUED job → claim → load into DuckLake with the file's own types (catalog in Postgres, parquet in the lake bucket) → profile with shapes →
 * version 1 with its columns' profiles.
 */
@SpringBootTest(properties = "cleanroom.worker.enabled=true")
@Import(TestcontainersConfiguration.class)
class ProfilePipelineTests {

	@Autowired
	WorkerTestSupport support;

	@Autowired
	JdbcClient db;

	@Test
	void messyCustomersCsvIsLoadedAsTextAndProfiledWithShapes() throws Exception {
		Upload upload = support.profiled("csv", fixture("customers.csv"));

		Map<String, Object> dataset = support.dataset(upload.datasetId());
		assertThat(dataset).containsEntry("status", "AWAITING_REVIEW").containsEntry("current_version", 1);
		String lakeTable = "ds_" + upload.datasetId().toString().replace("-", "");
		long snapshot = (Long) dataset.get("snapshot_id");
		assertThat(snapshot).isPositive();
		assertThat(support.versions(upload.datasetId())).singleElement().satisfies(version -> assertThat(version)
			.containsEntry("number", 1).containsEntry("snapshot_id", snapshot).containsEntry("action_id", null)
			.containsEntry("row_count", 200L));
		Map<String, Object> job = support.job(upload.jobId());
		assertThat(job).containsEntry("progress", 100).containsEntry("attempts", 1);
		assertThat(job.get("claimed_by")).asString().isNotBlank();

		// DuckLake: catalog in the ducklake schema, data as parquet in the lake bucket.
		assertThat(db.sql("SELECT table_name FROM ducklake.ducklake_table WHERE end_snapshot IS NULL").query(String.class).list())
			.contains(lakeTable);
		assertThat(support.s3().listObjectsV2(list -> list.bucket("lake")).contents())
			.anySatisfy(object -> assertThat(object.key()).contains(lakeTable).endsWith(".parquet"));

		Map<String, ColumnProfile> columns = support.profiles(upload.datasetId(), 1);
		assertThat(columns.keySet()).containsExactly("id", "first_name", "last_name", "email", "signup_date", "last_login",
				"age", "balance", "is_active", "country");
		// CSV carries no types: every column is text, exactly as in the file.
		assertThat(support.types(upload.datasetId(), 1).values()).containsOnly("VARCHAR");
		// Only what the column is, not LakeColumn's helpers.
		assertThat(db.sql("SELECT cast(columns -> 0 AS text) FROM dataset_version WHERE dataset_id = ?")
			.param(upload.datasetId()).query(String.class).single()).isEqualTo("""
					{"name": "id", "type": "VARCHAR", "position": 0}""");

		// Expected numbers follow from how the fixture was generated.
		assertColumn(columns, "first_name", 4, 0, 15);
		assertColumn(columns, "age", 4, 0, 58);
		assertColumn(columns, "country", 6, 4, 13);

		// 176 ISO dates and 16 written as dd/mm/yyyy.
		assertThat(columns.get("signup_date").shapes()).extracting(Shape::shape, Shape::count)
			.containsExactly(tuple("9999-99-99", 176L), tuple("99/99/9999", 16L));
		assertThat(columns.get("signup_date").shapeCount()).isEqualTo(2);
		// 187 two-digit ages and 9 "n/a": the placeholder has a shape of its own.
		assertThat(columns.get("age").shapes()).extracting(Shape::shape, Shape::count, Shape::distinctValues)
			.containsExactly(tuple("99", 187L, 57L), tuple("a/a", 9L, 1L));
		assertThat(columns.get("age").shapes().get(1).examples()).containsExactly("n/a");
		assertThat(columns.get("age").shapes().getFirst().examples()).hasSize(3);
		// Full length, never collapsed: Liam/Noah/… are Aaaa, Olivia is Aaaaaa.
		assertThat(columns.get("first_name").shapes()).extracting(Shape::shape)
			.containsExactly("Aaaa", "Aaaaa", "Aaaaaa", "Aaa");
		// Shapes are of trimmed values: " Belgium " is Aaaaaaa like Belgium.
		assertThat(columns.get("country").shapes()).extracting(Shape::shape, Shape::count)
			.startsWith(tuple("Aaaaaaa", 75L), tuple("Aaaaaa", 50L));
		assertThat(columns.get("balance").shapes()).extracting(Shape::shape).contains("€99,99");

		assertThat(columns.get("country").sampleValues()).containsExactly("France", "Germany", "Belgium", "Netherlands", "belgium");
		assertThat(columns.get("country").valueClusters()).extracting(ValueCluster::canonical, ValueCluster::totalCount)
			.containsExactly(tuple("Belgium", 55L), tuple("Germany", 50L), tuple("Netherlands", 35L));
		ValueCluster belgium = columns.get("country").valueClusters().getFirst();
		assertThat(belgium.variants()).extracting(Variant::value)
			.containsExactlyInAnyOrder("Belgium", "belgium", " Belgium ", "Belgie", "België");
		// Codes are not names: BE stays on its own, so it is in no cluster.
		assertThat(columns.get("country").valueClusters()).flatExtracting(ValueCluster::variants).extracting(Variant::value)
			.doesNotContain("BE", "NL", "France");
		// Unique-ish columns are not clustered.
		assertThat(columns.get("email").valueClusters()).isEmpty();
	}

	@Test
	void edgeCases() throws Exception {
		Upload upload = support.profiled("csv", fixture("edge-cases.csv"));

		Map<String, ColumnProfile> columns = support.profiles(upload.datasetId(), 1);
		// Headers with quotes and spaces survive as column names (and are quoted in every query).
		assertThat(columns.keySet()).containsExactly("weird \"quoted\" name", "with space", "all_null", "ninety_eight");
		assertColumn(columns, "with space", 0, 0, 50);
		assertThat(columns.get("with space").shapes()).extracting(Shape::shape, Shape::count)
			.containsExactly(tuple("99", 41L), tuple("9", 9L));
		assertColumn(columns, "all_null", 50, 0, 0);
		assertThat(columns.get("all_null").sampleValues()).isEmpty();
		assertThat(columns.get("all_null").shapes()).isEmpty();
		assertThat(columns.get("all_null").shapeCount()).isZero();
	}

	@Test
	void shapesKeepEveryCharacterAndKnowUnicodeLetters() throws Exception {
		Upload upload = support.profiled("csv", "name\nBelgië\nÉCOLE x1\nn/a\n".getBytes(StandardCharsets.UTF_8));

		assertThat(support.profiles(upload.datasetId(), 1).get("name").shapes()).extracting(Shape::shape)
			.containsExactlyInAnyOrder("Aaaaaa", "AAAAA a9", "a/a");
	}

	@Test
	void parquetKeepsItsTypes(@TempDir Path dir) throws Exception {
		Path parquet = dir.resolve("measurements.parquet");
		try (Connection duckdb = DriverManager.getConnection("jdbc:duckdb:"); Statement statement = duckdb.createStatement()) {
			statement.execute("CREATE TYPE mood AS ENUM ('happy', 'sad')");
			statement.execute("COPY (SELECT range AS n, 'item ' || range AS label, DATE '2024-01-01' + range::INT AS day, "
					+ "CASE WHEN range % 2 = 0 THEN 'happy' ELSE 'sad' END::mood AS mood, {'a': range} AS nested "
					+ "FROM range(20)) TO '" + parquet + "' (FORMAT parquet)");
		}
		Upload upload = support.profiled("parquet", Files.readAllBytes(parquet));

		Map<String, String> types = support.types(upload.datasetId(), 1);
		Map<String, ColumnProfile> columns = support.profiles(upload.datasetId(), 1);
		assertThat(types.get("n")).isEqualTo("BIGINT");
		assertThat(types.get("label")).isEqualTo("VARCHAR");
		assertThat(types.get("day")).isEqualTo("DATE");
		// Whatever the reader makes of the enum, the lake gets a type it can store.
		assertThat(types.get("mood")).isEqualTo("VARCHAR");
		assertThat(types.get("nested")).isEqualTo("STRUCT(a BIGINT)");
		// Typed columns get shapes of their string form; nested ones none.
		assertThat(columns.get("n").shapes()).extracting(Shape::shape, Shape::count)
			.containsExactlyInAnyOrder(tuple("9", 10L), tuple("99", 10L));
		assertThat(columns.get("day").shapes()).extracting(Shape::shape).containsExactly("9999-99-99");
		assertThat(columns.get("nested").shapes()).isEmpty();
		assertThat(columns.get("nested").distinctCount()).isEqualTo(20);
		assertThat(columns.get("n").blankCount()).isZero();
	}

	@Test
	void newlineDelimitedJsonKeepsItsTypes() throws Exception {
		Upload upload = support.profiled("ndjson", fixture("orders.ndjson"));

		Map<String, String> types = support.types(upload.datasetId(), 1);
		Map<String, ColumnProfile> columns = support.profiles(upload.datasetId(), 1);
		assertThat(types.get("order_id")).isEqualTo("BIGINT");
		assertThat(types.get("paid")).isEqualTo("BOOLEAN");
		assertThat(types.get("amount")).isEqualTo("DOUBLE");
		assertThat(columns.get("amount").shapes()).extracting(Shape::shape).contains("9.99", "9.9");
	}

	@Test
	void requeuedJobIsRunAgainEvenThoughItsLakeTableExists() throws Exception {
		Upload upload = support.profiled("csv", fixture("edge-cases.csv"));

		// As if the first worker crashed after loading the lake table and the API's reaper requeued the job.
		db.sql("UPDATE dataset SET status = 'UPLOADED', current_version_id = NULL WHERE id = ?").param(upload.datasetId()).update();
		db.sql("DELETE FROM dataset_version WHERE dataset_id = ?").param(upload.datasetId()).update();
		db.sql("UPDATE job SET status = 'QUEUED', claimed_by = NULL WHERE id = ?").param(upload.jobId()).update();

		await().atMost(TIMEOUT).until(() -> "DONE".equals(support.job(upload.jobId()).get("status"))
				&& (int) support.job(upload.jobId()).get("attempts") == 2);
		assertThat(support.dataset(upload.datasetId())).containsEntry("status", "AWAITING_REVIEW").containsEntry("current_version", 1);
		assertThat(support.profiles(upload.datasetId(), 1)).hasSize(4);
	}

	@Test
	void missingFileFailsTheJobAndItsDataset() {
		Upload upload = support.insertDataset("csv", 10);

		support.awaitJob(upload.jobId(), "FAILED");

		assertThat(support.dataset(upload.datasetId())).containsEntry("status", "FAILED");
		assertThat((String) support.job(upload.jobId()).get("message")).isNotBlank();
	}

	private static void assertColumn(Map<String, ColumnProfile> columns, String name, long nulls, long blanks, long distinct) {
		ColumnProfile column = columns.get(name);
		assertThat(column.nullCount()).as("%s nulls", name).isEqualTo(nulls);
		assertThat(column.blankCount()).as("%s blanks", name).isEqualTo(blanks);
		assertThat(column.distinctCount()).as("%s distinct", name).isEqualTo(distinct);
	}

}
