package com.zinevanhoof.cleanroom.scan.disguisednulls;

import static com.zinevanhoof.cleanroom.WorkerTestSupport.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.nio.charset.StandardCharsets;
import java.util.List;

import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.WorkerTestSupport;
import com.zinevanhoof.cleanroom.WorkerTestSupport.Scanning;
import com.zinevanhoof.cleanroom.WorkerTestSupport.Started;
import com.zinevanhoof.cleanroom.WorkerTestSupport.Upload;
import com.zinevanhoof.cleanroom.scan.ScanRepository;
import com.zinevanhoof.cleanroom.scan.disguisednulls.DisguisedNullsScanResult.Candidate;
import com.zinevanhoof.cleanroom.scan.disguisednulls.DisguisedNullsScanResult.ColumnResult;
import com.zinevanhoof.cleanroom.scan.disguisednulls.DisguisedNullsScanResult.Verdict;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * SCAN jobs for DISGUISED_NULLS on real infrastructure. No LLM runs in tests (its URL is a closed port), so this
 * covers the candidate search and the fallback: candidates without verdicts, and the job still succeeds.
 */
@SpringBootTest(properties = "cleanroom.worker.enabled=true")
@Import(TestcontainersConfiguration.class)
class ScanPipelineTests {

	@Autowired
	WorkerTestSupport support;

	@Autowired
	ScanRepository scans;

	@Test
	void placeholdersAreFoundByTheirShapesAndLeftForTheUserWhenTheAiIsUnavailable() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		long snapshots = support.lakeSnapshots();

		Scanning started = support.scan(upload.datasetId());
		support.awaitJob(started.jobId(), "DONE");

		assertThat(support.scanRow(started.scanId())).containsEntry("status", "SCANNED").containsEntry("base_version", 1);
		// A scan only looks: the dataset is still at version 1, and nothing was committed to the lake.
		assertThat(support.versions(upload.datasetId())).hasSize(1);
		assertThat(support.lakeSnapshots()).isEqualTo(snapshots);
		DisguisedNullsScanResult result = (DisguisedNullsScanResult) scans.findById(started.scanId()).orElseThrow().getResult();
		assertThat(result.aiAvailable()).isFalse();
		assertThat(result.aiMessage()).isNotBlank();
		// country is a text column, but the detector cannot be reached: its candidates come from SQL only.
		assertThat(result.detectorAvailable()).isFalse();
		assertThat(result.columns()).flatExtracting(ColumnResult::candidates)
			.extracting(Candidate::detectorScore).containsOnlyNulls();

		// id has only ordinary numbers and no blanks, so it is left out.
		assertThat(result.columns()).extracting(ColumnResult::name).containsExactly("age", "country", "birth_date");
		ColumnResult age = result.columns().getFirst();
		assertThat(age.position()).isEqualTo(1);
		assertThat(age.dataType()).isEqualTo("VARCHAR");
		assertThat(age.blankCount()).isEqualTo(2);
		// n/a and 999 repeat more than any real age, and - has no letter or digit. The 30 real ages (each once,
		// shape 99) are not candidates.
		assertThat(age.candidates()).extracting(Candidate::value, Candidate::count, Candidate::shape)
			.containsExactly(tuple("n/a", 3L, "a/a"), tuple("-", 2L, "-"), tuple("999", 2L, "999"));
		assertThat(age.candidates()).extracting(Candidate::verdict).containsOnly(Verdict.UNKNOWN);

		// The most frequent values are always asked about (the LLM tells Belgium apart from unknown).
		ColumnResult country = result.columns().get(1);
		assertThat(country.candidates()).extracting(Candidate::value)
			.containsExactly("Belgium", "Germany", "France", "unknown", "?");

		// 0000-00-00 is a known marker; N/A has a rare shape in a column of dates.
		ColumnResult birthDate = result.columns().get(2);
		assertThat(birthDate.blankCount()).isZero();
		assertThat(birthDate.candidates()).extracting(Candidate::value, Candidate::shape)
			.containsExactly(tuple("0000-00-00", "9999-99-99"), tuple("N/A", "A/A"));
	}

	@Test
	void withoutTheDetectorATextPlaceholderFromTheResearchCorpusIsStillAKnownMarker() throws Exception {
		Upload upload = support.profiled("csv", fixture("text-placeholders.csv"));

		Scanning started = support.scan(upload.datasetId());
		support.awaitJob(started.jobId(), "DONE");

		// "niet opgegeven" has no rare shape and is not among the most frequent values, but it is in
		// placeholder-markers.txt. Besides it the SQL rules offer the most frequent cities, and Almere: one edit from
		// the marker "altere", the price of matching typos (the LLM, when it runs, tells them apart).
		DisguisedNullsScanResult result = (DisguisedNullsScanResult) scans.findById(started.scanId()).orElseThrow().getResult();
		assertThat(result.detectorAvailable()).isFalse();
		assertThat(result.columns()).filteredOn(column -> column.name().equals("city")).singleElement()
			.satisfies(city -> assertThat(city.candidates()).extracting(Candidate::value)
				.containsExactlyInAnyOrder("Antwerpen", "Breda", "Gent", "Leiden", "Utrecht", "Almere", "niet opgegeven"));
	}

	@Test
	void knownMarkersAreComparedOnANormalisedKey() throws Exception {
		Upload upload = support.profiled("csv", fixture("hidden-markers.csv"));

		Scanning started = support.scan(upload.datasetId());
		support.awaitJob(started.jobId(), "DONE");

		DisguisedNullsScanResult result = (DisguisedNullsScanResult) scans.findById(started.scanId()).orElseThrow().getResult();
		// "N.v.t" matches the marker "nvt" without its dots, "nog te bepalen" is only in placeholder-markers.txt, and
		// "onebkend" is "onbekend" with two letters swapped (one Damerau-Levenshtein edit); the one repeated note is a
		// frequent value. The other notes, each written once, are not candidates.
		assertThat(result.columns()).filteredOn(column -> column.name().equals("opmerking")).singleElement()
			.satisfies(notes -> assertThat(notes.candidates()).extracting(Candidate::value)
				.containsExactlyInAnyOrder("N.v.t", "nog te bepalen", "onebkend", "Levering op dinsdag"));
		// 9999-12-31 has the shape of the real dates and occurs once: only the marker list finds it.
		assertThat(result.columns()).filteredOn(column -> column.name().equals("vervaldatum")).singleElement()
			.satisfies(dates -> assertThat(dates.candidates()).extracting(Candidate::value).containsExactly("9999-12-31"));
	}

	@Test
	void aMarkerThatOccursOnceIsNotPushedOutByMoreFrequentTyposOfMarkers() throws Exception {
		// 60,000 made-up names, each twice; about 160 of them are one edit from a marker (delite and delote from
		// delete, defatu from defaut), far more than the 30 candidates a column gets
		List<String> syllables = List.of("ka", "lo", "mi", "ra", "te", "su", "no", "vi", "de", "ga", "pe", "zo", "ri", "fa",
				"bu", "he", "ju", "wo", "ci", "xa", "ne", "ty", "qo", "sa", "ma", "li", "go", "re", "tu", "da", "po", "ve",
				"hi", "ko", "lu", "be", "na", "fi", "so", "mo");
		StringBuilder csv = new StringBuilder("name\n");
		for (int i = 0; i < 60_000; i++) {
			String name = syllables.get(i % 40) + syllables.get(i / 40 % 40) + syllables.get(i / 1600 % 40);
			csv.append(name).append('\n').append(name).append('\n');
		}
		csv.append("niet opgegeven\n");
		Upload upload = support.profiled("csv", csv.toString().getBytes(StandardCharsets.UTF_8));

		Scanning started = support.scan(upload.datasetId());
		support.awaitJob(started.jobId(), "DONE");

		DisguisedNullsScanResult result = (DisguisedNullsScanResult) scans.findById(started.scanId()).orElseThrow().getResult();
		// The exact marker is kept although every typo occurs more often; the list is still most frequent first.
		assertThat(result.columns()).singleElement().satisfies(column -> {
			assertThat(column.candidates()).hasSize(30);
			assertThat(column.candidates().getLast()).extracting(Candidate::value, Candidate::count)
				.containsExactly("niet opgegeven", 1L);
		});
	}

	@Test
	void aScanOfOneColumnOnlyLooksAtThatColumn() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));

		Scanning started = support.scan(upload.datasetId(), "[3]");
		support.awaitJob(started.jobId(), "DONE");

		assertThat(((DisguisedNullsScanResult) scans.findById(started.scanId()).orElseThrow().getResult()).columns())
			.extracting(ColumnResult::name).containsExactly("birth_date");
	}

	@Test
	void aScanLooksAtTheCurrentVersion() throws Exception {
		Upload upload = support.profiled("csv", fixture("placeholders.csv"));
		Started applied = support.apply(upload.datasetId(), "SET_VALUE", """
				{"type":"SET_VALUE","parts":[{"kind":"MATCHING","position":1,"column":"age","values":["n/a","-","999"],"blanks":true,
				 "from":{"kind":"TYPED"}}],"newValue":{"kind":"NULL"}}""");
		support.awaitJob(applied.jobId(), "DONE");

		Scanning started = support.scan(upload.datasetId());
		support.awaitJob(started.jobId(), "DONE");

		assertThat(support.scanRow(started.scanId())).containsEntry("base_version", 2);
		// Version 2 has no placeholders or blanks left in age.
		assertThat(((DisguisedNullsScanResult) scans.findById(started.scanId()).orElseThrow().getResult()).columns())
			.extracting(ColumnResult::name).containsExactly("country", "birth_date");
	}

}
