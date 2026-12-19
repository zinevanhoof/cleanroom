package com.zinevanhoof.cleanroom.action;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.zinevanhoof.cleanroom.Browser;
import com.zinevanhoof.cleanroom.KratosTestSupport;
import com.zinevanhoof.cleanroom.TestLake;
import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.WorkerResults;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.json.JsonMapper;

/**
 * Previewing a Set value(s) input through the API, on a real lake table: what it selects and would change per column
 * and per part, sample rows, and the problems applying it would run into.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PreviewTests {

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
	TestLake lake;

	@Test
	void aPreviewCountsWhatTheInputSelectsAndWhatTheValueWouldChange() throws Exception {
		Browser user = browser();
		UUID datasetId = lakeDataset(user);

		// country is n/a in every third row (400 of 1200); id is "1" in row 0, so setting rows 1-10 to "1" changes 9.
		assertThat(user.post(preview(datasetId), Map.of("parts", List.of(
				values(1, "country", List.of("n/a")), range(1, 0, 9, List.of(column(0, "id")))),
				"newValue", Map.of("kind", "TEXT", "text", "1"))))
			.hasStatusOk().bodyJson()
			.hasPathSatisfying("$.version", version -> version.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.problems.length()", problems -> problems.assertThat().isEqualTo(0))
			.hasPathSatisfying("$.columns[0].name", name -> name.assertThat().isEqualTo("id"))
			.hasPathSatisfying("$.columns[0].selected", selected -> selected.assertThat().isEqualTo(10))
			.hasPathSatisfying("$.columns[0].changed", changed -> changed.assertThat().isEqualTo(9))
			.hasPathSatisfying("$.columns[1].name", name -> name.assertThat().isEqualTo("country"))
			.hasPathSatisfying("$.columns[1].selected", selected -> selected.assertThat().isEqualTo(400))
			.hasPathSatisfying("$.columns[1].changed", changed -> changed.assertThat().isEqualTo(400))
			.hasPathSatisfying("$.parts[0]", count -> count.assertThat().isEqualTo(400))
			.hasPathSatisfying("$.parts[1]", count -> count.assertThat().isEqualTo(10))
			.hasPathSatisfying("$.samples.length()", samples -> samples.assertThat().isEqualTo(20))
			.hasPathSatisfying("$.samples[0].row", row -> row.assertThat().isEqualTo(0))
			.hasPathSatisfying("$.samples[0].cells.length()", cells -> cells.assertThat().isEqualTo(2))
			.hasPathSatisfying("$.samples[0].cells[1].before", before -> before.assertThat().isEqualTo("n/a"))
			.hasPathSatisfying("$.samples[1].cells.length()", cells -> cells.assertThat().isEqualTo(1))
			// After the ten rows of the range, only rows with n/a: 12, 15, ...
			.hasPathSatisfying("$.samples[10].row", row -> row.assertThat().isEqualTo(12));
	}

	@Test
	void withoutAValueOnlyTheSelectionIsCountedAndProblemsAreListed() throws Exception {
		Browser user = browser();
		UUID datasetId = lakeDataset(user);

		assertThat(user.post(preview(datasetId), Map.of("parts", List.of(
				values(1, "country", List.of("n/a")), range(1, 1190, 1300, List.of(column(1, "country"))),
				range(2, 0, 1, null)))))
			.hasStatusOk().bodyJson()
			.hasPathSatisfying("$.columns.length()", columns -> columns.assertThat().isEqualTo(2))
			.hasPathSatisfying("$.columns[1].selected", selected -> selected.assertThat().isEqualTo(400 + 1))
			.hasPathSatisfying("$.columns[1].changed", changed -> changed.assertThat().isNull())
			.hasPathSatisfying("$.parts[1]", count -> count.assertThat().isNull())
			// Rows of another version are a problem for applying, but still shown.
			.hasPathSatisfying("$.parts[2]", count -> count.assertThat().isEqualTo(4))
			.hasPathSatisfying("$.problems.length()", problems -> problems.assertThat().isEqualTo(2))
			.hasPathSatisfying("$.problems[0].error", error -> error.assertThat().isEqualTo("invalid_request"))
			.hasPathSatisfying("$.problems[0].part", part -> part.assertThat().isEqualTo(1))
			.hasPathSatisfying("$.problems[1].error", error -> error.assertThat().isEqualTo("stale_input"))
			.hasPathSatisfying("$.problems[1].part", part -> part.assertThat().isEqualTo(2));
	}

	private static String preview(UUID datasetId) {
		return "/api/datasets/" + datasetId + "/preview";
	}

	private static Map<String, Object> values(int position, String column, List<String> values) {
		return Map.of("kind", "MATCHING", "position", position, "column", column, "values", values, "blanks", false,
				"from", Map.of("kind", "GRID"));
	}

	private static Map<String, Object> range(int version, long from, long to, List<Map<String, Object>> columns) {
		Map<String, Object> range = new HashMap<>(Map.of("kind", "RANGE", "version", version,
				"rows", Map.of("from", from, "to", to)));
		range.put("columns", columns);
		return range;
	}

	private static Map<String, Object> column(int position, String name) {
		return Map.of("position", position, "name", name);
	}

	private Browser browser() {
		return new Browser(mvc, json, kratos.signIn(true));
	}

	/** Version 1 is a real lake table of 1200 rows: id 1 to 1200, country n/a in every third row, else Belgium. */
	private UUID lakeDataset(Browser user) throws Exception {
		UUID datasetId = user.uploadAndConfirm("customers.csv", CSV);
		long v1 = lake.write("CREATE TABLE %s AS SELECT CAST(range + 1 AS VARCHAR) AS id, "
			.formatted(TestLake.table(datasetId)) + "CASE WHEN range % 3 = 0 THEN 'n/a' ELSE 'Belgium' END AS country FROM range(1200)");
		new WorkerResults(db).profiled(datasetId, v1, 1200);
		return datasetId;
	}

}
