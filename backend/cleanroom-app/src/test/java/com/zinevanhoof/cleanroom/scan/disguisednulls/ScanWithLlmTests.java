package com.zinevanhoof.cleanroom.scan.disguisednulls;

import static com.zinevanhoof.cleanroom.WorkerTestSupport.fixture;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.zinevanhoof.cleanroom.DetectorContainer;
import com.zinevanhoof.cleanroom.TestLlm;
import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.WorkerTestSupport;
import com.zinevanhoof.cleanroom.WorkerTestSupport.Scanning;
import com.zinevanhoof.cleanroom.WorkerTestSupport.Upload;
import com.zinevanhoof.cleanroom.scan.ScanRepository;
import com.zinevanhoof.cleanroom.scan.disguisednulls.DisguisedNullsScanResult.Candidate;
import com.zinevanhoof.cleanroom.scan.disguisednulls.DisguisedNullsScanResult.ColumnResult;
import com.zinevanhoof.cleanroom.scan.disguisednulls.DisguisedNullsScanResult.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * SCAN jobs with a real LLM ({@link TestLlm}: skipped unless {@value TestLlm#VARIABLE} names one, e.g.
 * {@code CLEANROOM_TEST_LLM_URL=http://localhost:8090/v1}) and the real placeholder detector ({@link DetectorContainer};
 * skipped when its image is not built). The LLM tells TEXT from OTHER columns and lists the placeholders; the
 * assertions are about placeholders any reasonable model finds, not about the model's quality.
 */
@SpringBootTest(properties = "cleanroom.worker.enabled=true")
@Import({ TestcontainersConfiguration.class, ScanWithLlmTests.Services.class })
@EnabledIf("servicesAvailable")
class ScanWithLlmTests {

	static boolean servicesAvailable() {
		return TestLlm.configured() && DetectorContainer.imageBuilt();
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class Services {

		@Bean
		DetectorContainer detectorContainer() {
			DetectorContainer detector = new DetectorContainer();
			detector.start();
			return detector;
		}

		@Bean
		TestLlm testLlm() {
			return Objects.requireNonNull(TestLlm.fromEnvironment());
		}

	}

	@Autowired
	WorkerTestSupport support;

	@Autowired
	ScanRepository scans;

	@Test
	void theLlmListsThePlaceholdersOfTextColumnsFromTheDetectorsCandidatesAndOfOtherColumnsFromTheirShapes() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));

		Scanning started = support.scan(upload.datasetId());
		support.awaitJob(started.jobId(), "DONE");

		DisguisedNullsScanResult result = (DisguisedNullsScanResult) scans.findById(started.scanId()).orElseThrow().getResult();
		assertThat(result.aiAvailable()).isTrue();
		assertThat(result.detectorAvailable()).isTrue();
		Map<String, ColumnResult> columns = byName(result);
		// Every suggestion is a placeholder the LLM listed, with its count from the data.
		assertThat(columns.values()).flatExtracting(ColumnResult::candidates)
			.allSatisfy(candidate -> {
				assertThat(candidate.verdict()).isEqualTo(Verdict.NULL);
				assertThat(candidate.count()).isPositive();
			});

		// country holds words: a TEXT column, so its values went through the detector (scores) to the LLM.
		assertThat(columns.get("country").candidates()).extracting(Candidate::value)
			.contains("unknown", "?")
			.doesNotContain("Belgium", "Germany", "France");
		assertThat(columns.get("country").candidates()).extracting(Candidate::detectorScore).doesNotContainNull();

		// age (numbers) and birth_date (dates) are OTHER: the LLM saw their shapes and examples only.
		assertThat(columns.get("age").blankCount()).isEqualTo(2);
		assertThat(columns.get("age").candidates()).extracting(Candidate::value).contains("n/a", "-")
			.allSatisfy(value -> assertThat(value).doesNotMatch("[1-8][0-9]"));
		assertThat(columns.get("birth_date").candidates()).extracting(Candidate::value).contains("0000-00-00", "N/A");
		assertThat(columns.get("age").candidates()).extracting(Candidate::detectorScore).containsOnlyNulls();
		assertThat(columns.get("birth_date").candidates()).extracting(Candidate::detectorScore).containsOnlyNulls();
	}

	@Test
	void aTextPlaceholderNoShapeRuleCatchesIsFoundThroughTheDetector() throws Exception {
		Upload upload = support.profiled("csv", fixture("text-placeholders.csv"));

		// Only city (position 1): the TEXT/OTHER question is asked for that one column.
		Scanning started = support.scan(upload.datasetId(), "[1]");
		support.awaitJob(started.jobId(), "DONE");

		DisguisedNullsScanResult result = (DisguisedNullsScanResult) scans.findById(started.scanId()).orElseThrow().getResult();
		assertThat(result.columns()).extracting(ColumnResult::name).containsExactly("city");
		assertThat(result.columns().getFirst().candidates()).extracting(Candidate::value)
			.contains("niet opgegeven")
			.doesNotContain("Antwerpen", "Gent", "Utrecht", "Leiden", "Breda");
	}

	@Test
	void markersAndFrequentValuesAreShownToTheLlmBesidesTheShapes() throws Exception {
		Upload upload = support.profiled("csv", fixture("hidden-markers.csv"));

		Scanning started = support.scan(upload.datasetId());
		support.awaitJob(started.jobId(), "DONE");

		Map<String, ColumnResult> columns = byName((DisguisedNullsScanResult) scans.findById(started.scanId()).orElseThrow().getResult());
		assertThat(columns).containsOnlyKeys("vervaldatum", "opmerking");
		// vervaldatum is OTHER; 9999-12-31 has the shape of the 37 real dates and is not among that shape's examples,
		// so the LLM sees it only as an SQL candidate (a known marker).
		assertThat(columns.get("vervaldatum").candidates()).extracting(Candidate::value).containsExactly("9999-12-31");
		// The repeated real note was shown as a frequent value and is not a placeholder. ("nog te bepalen" is shown too,
		// as a known marker, but in a column of remarks it can be a real remark, so the model may keep it.)
		assertThat(columns.get("opmerking").candidates()).extracting(Candidate::value)
			.contains("N.v.t")
			.doesNotContain("Levering op dinsdag");
	}

	private static Map<String, ColumnResult> byName(DisguisedNullsScanResult result) {
		return result.columns().stream().collect(Collectors.toMap(ColumnResult::name, Function.identity()));
	}

}
