package com.zinevanhoof.cleanroom.scan.disguisednulls;

import static com.zinevanhoof.cleanroom.WorkerTestSupport.fixture;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.zinevanhoof.cleanroom.DetectorContainer;
import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.WorkerTestSupport;
import com.zinevanhoof.cleanroom.WorkerTestSupport.Scanning;
import com.zinevanhoof.cleanroom.WorkerTestSupport.Upload;
import com.zinevanhoof.cleanroom.scan.ScanRepository;
import com.zinevanhoof.cleanroom.scan.disguisednulls.DisguisedNullsScanResult.Candidate;
import com.zinevanhoof.cleanroom.scan.disguisednulls.DisguisedNullsScanResult.ColumnResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * SCAN jobs with the real placeholder detector ({@link DetectorContainer}; skipped when its image is not built).
 * Still no LLM, so candidates stay unjudged.
 */
@SpringBootTest(properties = "cleanroom.worker.enabled=true")
@Import({ TestcontainersConfiguration.class, ScanWithDetectorTests.Detector.class })
@EnabledIf("com.zinevanhoof.cleanroom.DetectorContainer#imageBuilt")
class ScanWithDetectorTests {

	@TestConfiguration(proxyBeanMethods = false)
	static class Detector {

		@Bean
		DetectorContainer detectorContainer() {
			DetectorContainer detector = new DetectorContainer();
			detector.start();
			return detector;
		}

	}

	@Autowired
	WorkerTestSupport support;

	@Autowired
	ScanRepository scans;

	@Test
	void aPlaceholderInATextColumnThatNoShapeRuleCatchesIsSuggestedByTheDetector() throws Exception {
		Upload upload = support.profiled("csv", fixture("text-placeholders.csv"));

		Scanning started = support.scan(upload.datasetId());
		support.awaitJob(started.jobId(), "DONE");

		DisguisedNullsScanResult result = (DisguisedNullsScanResult) scans.findById(started.scanId()).orElseThrow().getResult();
		assertThat(result.detectorAvailable()).isTrue();
		Map<String, ColumnResult> columns = result.columns().stream()
			.collect(Collectors.toMap(ColumnResult::name, Function.identity()));

		// "niet opgegeven" is not among the most frequent values and city has no usual shape; the SQL rules know it as
		// a marker from the research corpus, and the detector scores it high on its own.
		assertThat(columns.get("city").candidates()).filteredOn(candidate -> candidate.value().equals("niet opgegeven"))
			.singleElement()
			.satisfies(candidate -> {
				assertThat(candidate.count()).isEqualTo(2);
				assertThat(candidate.shape()).isEqualTo("aaaa aaaaaaaaa");
				assertThat(candidate.detectorScore()).isGreaterThan(4.0);
			});
		// The SQL candidates of the text column (its most frequent cities) got scores too.
		assertThat(columns.get("city").candidates()).extracting(Candidate::detectorScore).doesNotContainNull();

		// age holds numbers, so it is no text column: its candidates (? and the most frequent ages) come from SQL and
		// are not scored.
		assertThat(columns.get("age").candidates()).extracting(Candidate::value).contains("?");
		assertThat(columns.get("age").candidates()).extracting(Candidate::detectorScore).containsOnlyNulls();
	}

	@Test
	void everyValueOfABigTextColumnIsScored() throws Exception {
		// 60,000 made-up names, each once, that all sort before the placeholder: it is the column's last value (most
		// frequent first, then by value), past the 50,000 that used to be all the detector saw
		List<String> syllables = List.of("ba", "be", "bo", "da", "de", "do", "fa", "fe", "fo", "ga", "ge", "go", "ha", "he",
				"ho", "ka", "ke", "ko", "la", "le", "lo", "ma", "me", "mo", "bu", "du", "fu", "gu", "hu", "ku", "lu", "mu",
				"bi", "di", "fi", "gi", "hi", "ki", "li", "mi");
		StringBuilder csv = new StringBuilder("name\n");
		for (int i = 0; i < 60_000; i++)
			csv.append(syllables.get(i % 40)).append(syllables.get(i / 40 % 40)).append(syllables.get(i / 1600 % 40)).append('\n');
		csv.append("niet opgegeven\n");
		Upload upload = support.profiled("csv", csv.toString().getBytes(StandardCharsets.UTF_8));

		Scanning started = support.scan(upload.datasetId());
		support.awaitJob(started.jobId(), "DONE");

		DisguisedNullsScanResult result = (DisguisedNullsScanResult) scans.findById(started.scanId()).orElseThrow().getResult();
		assertThat(result.detectorAvailable()).isTrue();
		// a known marker, so an SQL candidate either way; that it has a score shows the detector saw it
		assertThat(result.columns()).singleElement()
			.satisfies(column -> assertThat(column.candidates())
				.filteredOn(candidate -> candidate.value().equals("niet opgegeven"))
				.singleElement()
				.satisfies(candidate -> assertThat(candidate.detectorScore()).isNotNull()));
	}

}
