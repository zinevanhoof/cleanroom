package com.zinevanhoof.cleanroom.scan.disguisednulls;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.zinevanhoof.cleanroom.config.WorkerProperties;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.ObjectWriteContext;
import tools.jackson.core.json.JsonFactory;

/**
 * Client of the placeholder detector service (detector/rust-detector, {@code POST /score}): a static-embedding
 * model that scores every distinct value of a column; the higher the score, the more likely the value is a placeholder
 * for "no value". Scores are relative to the column, so they rank values rather than say yes or no, and a column is
 * always scored whole.
 * <p>
 * A column can have millions of distinct values, so neither side holds them as one JSON document: the request is
 * written to a file, a line per value ({@link Request}), and sent as {@code application/x-ndjson}; the answer is read
 * a score at a time and handed to a {@link Scores} per column, which keeps what it needs.
 */
@Component
class PlaceholderDetector {

	private static final MediaType NDJSON = MediaType.parseMediaType("application/x-ndjson");

	/** One JSON value per line. */
	private static final JsonFactory JSON = JsonFactory.builder().rootValueSeparator("\n").build();

	private final RestClient rest;

	private final WorkerProperties.Detector settings;

	PlaceholderDetector(RestClient.Builder builder, WorkerProperties properties) {
		this.settings = properties.detector();
		this.rest = builder.baseUrl(settings.url())
			.requestFactory(ClientHttpRequestFactoryBuilder.detect()
				.build(HttpClientSettings.defaults().withTimeouts(settings.connectTimeout(), settings.readTimeout())))
			.build();
	}

	/**
	 * A request being written: first {@code {"columns": n}}, then per distinct value {@code [column, value, count]}.
	 * Columns may have no values; a column's scores come back in the order its values were written.
	 */
	static final class Request implements AutoCloseable {

		private final JsonGenerator out;

		private final int columns;

		Request(Path file, int columns) throws IOException {
			this.out = JSON.createGenerator(ObjectWriteContext.empty(), Files.newOutputStream(file));
			this.columns = columns;
			out.writeStartObject();
			out.writeNumberProperty("columns", columns);
			out.writeEndObject();
		}

		/**
		 * @param column the column's position in the request, from 0
		 * @param value  as the user sees it (the service lowercases it itself)
		 * @param count  how many cells hold it, at least 1
		 */
		void value(int column, String value, long count) {
			if (column < 0 || column >= columns)
				throw new IllegalArgumentException("The request has " + columns + " columns, not column " + column);
			out.writeStartArray();
			out.writeNumber(column);
			out.writeString(value);
			out.writeNumber(count);
			out.writeEndArray();
		}

		@Override
		public void close() {
			out.close();
		}
	}

	/** Takes one column's scores as they are read: higher = more likely a placeholder. */
	interface Scores {

		/** How many values were written for this column. */
		int size();

		/** @param index the value's position among its column's values, in the order they were written */
		void accept(int index, double score);
	}

	/**
	 * Send a written request (all columns of a dataset at once: the service scores them in parallel).
	 *
	 * @param columns one per column of the request, in order
	 * @throws org.springframework.web.client.RestClientException when the service cannot be reached or refuses the
	 *         request (the message then holds its {@code {"error": ...}} answer)
	 * @throws IllegalStateException when the answer does not match the request
	 */
	void score(Path request, List<? extends Scores> columns) {
		rest.post().uri("/score").contentType(NDJSON).body(new FileSystemResource(request)).exchange((sent, response) -> {
			if (response.getStatusCode().isError())
				throw response.createException();
			read(response.getBody(), columns);
			return null;
		});
	}

	/** Reads {@code {"columns": [{"scores": [...]}, ...]}} a score at a time. */
	private static void read(InputStream body, List<? extends Scores> columns) {
		try (JsonParser parser = JSON.createParser(ObjectReadContext.empty(), body)) {
			expect(parser, JsonToken.START_OBJECT);
			expectName(parser, "columns");
			expect(parser, JsonToken.START_ARRAY);
			int column = 0;
			while (parser.nextToken() == JsonToken.START_OBJECT) {
				if (column >= columns.size())
					throw new IllegalStateException("The detector answered with more than " + columns.size() + " columns");
				Scores scores = columns.get(column);
				expectName(parser, "scores");
				expect(parser, JsonToken.START_ARRAY);
				int index = 0;
				while (parser.nextToken() != JsonToken.END_ARRAY) {
					if (index >= scores.size())
						throw new IllegalStateException("The detector answered with more scores than column %d has values"
							.formatted(column));
					scores.accept(index++, parser.getDoubleValue());
				}
				if (index != scores.size())
					throw new IllegalStateException("The detector answered with %d scores for the %d values of column %d"
						.formatted(index, scores.size(), column));
				expect(parser, JsonToken.END_OBJECT);
				column++;
			}
			if (column != columns.size())
				throw new IllegalStateException("The detector answered with " + column + " of " + columns.size() + " columns");
		}
	}

	private static void expect(JsonParser parser, JsonToken token) {
		JsonToken next = parser.nextToken();
		if (next != token)
			throw new IllegalStateException("Unexpected answer from the detector: " + next + " where " + token + " belongs");
	}

	private static void expectName(JsonParser parser, String name) {
		expect(parser, JsonToken.PROPERTY_NAME);
		if (!name.equals(parser.currentName()))
			throw new IllegalStateException("Unexpected answer from the detector: \"" + parser.currentName() + "\" where \""
					+ name + "\" belongs");
	}

	/**
	 * The values of one column that become candidates: the {@code topValues} best scores above {@code minScore}, plus
	 * every score above {@code sureScore} (so a column with many placeholders is not cut off), {@code maxPerColumn} at
	 * most (see {@link WorkerProperties.Detector}). Scores only go down along the list, so the picks are always among
	 * its first {@code maxPerColumn}.
	 *
	 * @param best the column's highest scores, best first: at least its {@code maxPerColumn} best
	 * @return positions in {@code best}
	 */
	List<Integer> picks(List<Double> best) {
		List<Integer> picks = new ArrayList<>();
		for (int rank = 0; rank < best.size() && picks.size() < settings.maxPerColumn(); rank++) {
			double score = best.get(rank);
			if (score > settings.sureScore() || (rank < settings.topValues() && score > settings.minScore()))
				picks.add(rank);
		}
		return picks;
	}

}
