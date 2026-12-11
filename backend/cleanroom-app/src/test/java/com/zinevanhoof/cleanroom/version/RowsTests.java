package com.zinevanhoof.cleanroom.version;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import com.zinevanhoof.cleanroom.Browser;
import com.zinevanhoof.cleanroom.GarageContainer;
import com.zinevanhoof.cleanroom.KratosTestSupport;
import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.WorkerResults;
import com.zinevanhoof.cleanroom.lake.LakeConnections;
import com.zinevanhoof.cleanroom.lake.LakeSettings;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.json.JsonMapper;

/**
 * The rows endpoint against a real lake: tables are written the way the worker writes them (DuckLake catalog in the
 * Postgres container, parquet in Garage) and the API reads them back by version.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class RowsTests {

	private static final byte[] CSV = "id,country\n1,Belgium\n".getBytes(StandardCharsets.UTF_8);

	@Autowired
	MockMvcTester mvc;

	@Autowired
	KratosTestSupport kratos;

	@Autowired
	JsonMapper json;

	@Autowired
	JdbcClient db;

	@Autowired
	GarageContainer garage;

	@Autowired
	JdbcConnectionDetails postgres;

	@Test
	void rowsArePagedInOrder() throws Exception {
		Browser user = browser();
		UUID datasetId = lakeDataset(user);

		assertThat(user.get("/api/datasets/" + datasetId + "/rows")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.version", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.totalRows", total -> total.assertThat().isEqualTo(1200))
			.hasPathSatisfying("$.columns[1].name", name -> name.assertThat().isEqualTo("country"))
			.hasPathSatisfying("$.columns[1].dataType", type -> type.assertThat().isEqualTo("VARCHAR"))
			.hasPathSatisfying("$.rows.length()", length -> length.assertThat().isEqualTo(200))
			.hasPathSatisfying("$.rows[0][0]", id -> id.assertThat().isEqualTo("1"))
			.hasPathSatisfying("$.rows[0][1]", country -> country.assertThat().isEqualTo("n/a"))
			.hasPathSatisfying("$.rows[1][1]", country -> country.assertThat().isEqualTo("Belgium"));

		assertThat(user.get("/api/datasets/" + datasetId + "/rows?offset=1100&limit=500")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.offset", offset -> offset.assertThat().isEqualTo(1100))
			.hasPathSatisfying("$.rows.length()", length -> length.assertThat().isEqualTo(100))
			.hasPathSatisfying("$.rows[0][0]", id -> id.assertThat().isEqualTo("1101"));
		assertThat(user.get("/api/datasets/" + datasetId + "/rows?limit=5000")).bodyJson()
			.hasPathSatisfying("$.rows.length()", length -> length.assertThat().isEqualTo(500));
		assertThat(user.get("/api/datasets/" + datasetId + "/rows?offset=5000")).bodyJson()
			.hasPathSatisfying("$.rows.length()", length -> length.assertThat().isEqualTo(0));
		assertThat(user.get("/api/datasets/" + datasetId + "/rows?offset=-1")).hasStatus(HttpStatus.BAD_REQUEST);
	}

	@Test
	void eachVersionIsReadAtItsOwnSnapshot() throws Exception {
		Browser user = browser();
		UUID datasetId = lakeDataset(user);
		// Read once, so the API's lake is attached before the next version exists.
		assertThat(user.get("/api/datasets/" + datasetId + "/rows")).hasStatusOk();

		// What an applied action does: the n/a placeholders become NULL in a new snapshot, recorded as version 2.
		long v2 = write("UPDATE %s SET country = NULL WHERE country = 'n/a'".formatted(table(datasetId)));
		UUID actionId = UUID.randomUUID();
		db.sql("""
				INSERT INTO action (id, dataset_id, type, status, base_version, params, result_version, cells_changed, created_at, updated_at)
				VALUES (?, ?, 'SET_NULL', 'APPLIED', 1, '{"type":"SET_NULL","selection":{"columns":[{"position":1,"values":["n/a"],"blanks":false}]}}',
				        2, 400, now(), now())""").params(actionId, datasetId).update();
		new WorkerResults(db).version(datasetId, 2, v2, 0, actionId, 1200);

		assertThat(user.get("/api/datasets/" + datasetId + "/rows")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.version", version -> version.assertThat().isEqualTo(2))
			.hasPathSatisfying("$.rows[0][1]", country -> country.assertThat().isNull())
			.hasPathSatisfying("$.rows[1][1]", country -> country.assertThat().isEqualTo("Belgium"));
		assertThat(user.get("/api/datasets/" + datasetId + "/rows?version=1")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.version", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.rows[0][1]", country -> country.assertThat().isEqualTo("n/a"));
		assertThat(user.get("/api/datasets/" + datasetId + "/rows?version=3")).hasStatus(HttpStatus.NOT_FOUND);
	}

	@Test
	void aRewrittenVersionIsPagedFromItsFirstRowId() throws Exception {
		Browser user = browser();
		UUID datasetId = lakeDataset(user);

		// What restore does: all rows are replaced in one transaction, so version 2's rows get new rowids.
		String table = table(datasetId);
		long v2 = write("BEGIN; DELETE FROM %s; INSERT INTO %s SELECT CAST(range + 1 AS VARCHAR), 'Restored' FROM range(1200) ORDER BY range; COMMIT"
			.formatted(table, table));
		long firstRowId = query("SELECT min(rowid) FROM %s AT (VERSION => %d)".formatted(table, v2));
		assertThat(firstRowId).isGreaterThanOrEqualTo(1200);
		UUID actionId = UUID.randomUUID();
		db.sql("""
				INSERT INTO action (id, dataset_id, type, status, base_version, params, result_version, cells_changed, created_at, updated_at)
				VALUES (?, ?, 'RESTORE', 'APPLIED', 1, '{"type":"RESTORE","targetVersion":1}', 2, 1200, now(), now())""").params(actionId, datasetId).update();
		new WorkerResults(db).version(datasetId, 2, v2, firstRowId, actionId, 1200);

		assertThat(user.get("/api/datasets/" + datasetId + "/rows?limit=3")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.rows.length()", length -> length.assertThat().isEqualTo(3))
			.hasPathSatisfying("$.rows[0][0]", id -> id.assertThat().isEqualTo("1"))
			.hasPathSatisfying("$.rows[0][1]", country -> country.assertThat().isEqualTo("Restored"));
		assertThat(user.get("/api/datasets/" + datasetId + "/rows?offset=1100&limit=500")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.rows.length()", length -> length.assertThat().isEqualTo(100))
			.hasPathSatisfying("$.rows[0][0]", id -> id.assertThat().isEqualTo("1101"))
			.hasPathSatisfying("$.rows[99][0]", id -> id.assertThat().isEqualTo("1200"));
		assertThat(user.get("/api/datasets/" + datasetId + "/rows?version=1&offset=1199")).hasStatusOk().bodyJson()
			.hasPathSatisfying("$.rows.length()", length -> length.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.rows[0][1]", country -> country.assertThat().isEqualTo("Belgium"));
	}

	@Test
	void otherUsersRowsAreNotFound() throws Exception {
		UUID datasetId = lakeDataset(browser());

		assertThat(browser().get("/api/datasets/" + datasetId + "/rows")).hasStatus(HttpStatus.NOT_FOUND);
	}

	private Browser browser() {
		return new Browser(mvc, json, kratos.signIn(true));
	}

	/** A profiled dataset whose version 1 is a real lake table of 1200 rows; every third country is "n/a". */
	private UUID lakeDataset(Browser user) throws Exception {
		UUID datasetId = user.uploadAndConfirm("customers.csv", CSV);
		long v1 = write("CREATE TABLE %s AS SELECT CAST(range + 1 AS VARCHAR) AS id, "
				.formatted(table(datasetId)) + "CASE WHEN range % 3 = 0 THEN 'n/a' ELSE 'Belgium' END AS country FROM range(1200)");
		new WorkerResults(db).profiled(datasetId, v1, 1200);
		return datasetId;
	}

	private static String table(UUID datasetId) {
		return LakeConnections.LAKE + ".main.ds_" + datasetId.toString().replace("-", "");
	}

	/** Runs SQL on a writable lake connection, as the worker does, and returns the new snapshot. */
	private long write(String sql) throws Exception {
		return lake(statement -> {
			statement.execute(sql);
			return single(statement, "SELECT id FROM ducklake_current_snapshot('lake')");
		});
	}

	/** The single number a query on the lake returns. */
	private long query(String sql) throws Exception {
		return lake(statement -> single(statement, sql));
	}

	private long lake(LakeWork work) throws Exception {
		LakeSettings settings = new LakeSettings(URI.create(garage.s3Endpoint()), "garage", GarageContainer.ACCESS_KEY,
				GarageContainer.SECRET_KEY, "lake", postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword(),
				"256MB", 1, null, null);
		try (Connection connection = DriverManager.getConnection("jdbc:duckdb:")) {
			LakeConnections.configure(connection, settings, false);
			try (Statement statement = connection.createStatement()) {
				return work.run(statement);
			}
		}
	}

	private static long single(Statement statement, String sql) throws Exception {
		try (ResultSet result = statement.executeQuery(sql)) {
			result.next();
			return result.getLong(1);
		}
	}

	@FunctionalInterface
	private interface LakeWork {

		long run(Statement statement) throws Exception;

	}

}
