package com.zinevanhoof.cleanroom.scan.disguisednulls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import com.zinevanhoof.cleanroom.DetectorContainer;
import com.zinevanhoof.cleanroom.config.WorkerProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/** The client against the real detector service ({@link DetectorContainer}; skipped when its image is not built). */
@EnabledIf("com.zinevanhoof.cleanroom.DetectorContainer#imageBuilt")
class PlaceholderDetectorTests {

	private static DetectorContainer service;

	private static PlaceholderDetector detector;

	@TempDir
	Path directory;

	@BeforeAll
	static void startService() {
		service = new DetectorContainer();
		service.start();
		// the worker's settings with their defaults, except the detector's URL
		WorkerProperties properties = new Binder(new MapConfigurationPropertySource(Map.of("cleanroom.worker.detector.url", service.url())))
			.bindOrCreate("cleanroom.worker", WorkerProperties.class);
		detector = new PlaceholderDetector(RestClient.builder(), properties);
	}

	@AfterAll
	static void stopService() {
		if (service != null)
			service.stop();
	}

	/** Keeps every score of a column. */
	private static final class AllScores implements PlaceholderDetector.Scores {

		private final int size;

		final List<Double> scores = new ArrayList<>();

		AllScores(int size) {
			this.size = size;
		}

		@Override
		public int size() {
			return size;
		}

		@Override
		public void accept(int index, double score) {
			assertThat(index).isEqualTo(scores.size());
			scores.add(score);
		}
	}

	private static List<String> cities() {
		List<String> values = new ArrayList<>(List.of("Amsterdam", "Rotterdam", "Utrecht", "Eindhoven", "Groningen",
				"Tilburg", "Almere", "Breda", "Nijmegen", "Apeldoorn", "Haarlem", "Arnhem", "Enschede", "Amersfoort",
				"Zaanstad", "Leiden", "Maastricht", "Dordrecht", "Zoetermeer", "Zwolle"));
		values.add("onbekend");
		return values;
	}

	@Test
	void thePlaceholderInAColumnOfCitiesGetsTheHighestScore() throws Exception {
		List<String> values = cities();
		Path file = directory.resolve("request.ndjson");
		try (PlaceholderDetector.Request request = new PlaceholderDetector.Request(file, 2)) {
			for (int i = 0; i < values.size(); i++)
				request.value(0, values.get(i), 3 + i % 5);
		}
		AllScores cities = new AllScores(values.size());
		AllScores empty = new AllScores(0);

		detector.score(file, List.of(cities, empty));

		assertThat(cities.scores).hasSize(values.size());
		int best = IntStream.range(0, values.size()).boxed()
			.max((a, b) -> Double.compare(cities.scores.get(a), cities.scores.get(b))).orElseThrow();
		assertThat(values.get(best)).isEqualTo("onbekend");
		assertThat(empty.scores).isEmpty();
	}

	@Test
	void everyValueOfABigColumnIsScored() throws Exception {
		// more distinct values than the worker used to send (50,000), with the placeholder last
		List<String> syllables = List.of("ka", "lo", "mi", "ra", "te", "su", "no", "vi", "de", "ga", "pe", "zo", "ri",
				"fa", "bu", "he", "ju", "wo", "ci", "xa", "ne", "ty", "qo", "sa", "ma", "li", "go", "re", "tu", "da", "po",
				"ve", "hi", "ko", "lu", "be", "na", "fi", "so", "mo");
		int size = 64_001;
		Path file = directory.resolve("request.ndjson");
		try (PlaceholderDetector.Request request = new PlaceholderDetector.Request(file, 1)) {
			for (int i = 0; i < size - 1; i++)
				request.value(0, syllables.get(i % 40) + syllables.get(i / 40 % 40) + syllables.get(i / 1600 % 40), 1 + i % 5);
			request.value(0, "onbekend", 3);
		}
		AllScores column = new AllScores(size);

		detector.score(file, List.of(column));

		assertThat(column.scores).hasSize(size);
		double placeholder = column.scores.getLast();
		assertThat(column.scores.stream().filter(score -> score > placeholder).count()).isLessThan(10);
	}

	@Test
	void aCountTheServiceRefusesComesBackAsAnErrorWithItsReason() throws Exception {
		Path file = directory.resolve("request.ndjson");
		try (PlaceholderDetector.Request request = new PlaceholderDetector.Request(file, 1)) {
			request.value(0, "a", 1);
			request.value(0, "b", 0);
		}

		assertThatThrownBy(() -> detector.score(file, List.of(new AllScores(2))))
			.isInstanceOf(HttpClientErrorException.BadRequest.class)
			.hasMessageContaining("every count must be a positive number");
	}

	@Test
	void anAnswerWithOtherColumnsThanWereSentIsRefused() throws Exception {
		Path file = directory.resolve("request.ndjson");
		try (PlaceholderDetector.Request request = new PlaceholderDetector.Request(file, 1)) {
			request.value(0, "a", 1);
		}

		// the request has one column, but two are expected back
		assertThatThrownBy(() -> detector.score(file, List.of(new AllScores(1), new AllScores(0))))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("1 of 2 columns");
	}

}
