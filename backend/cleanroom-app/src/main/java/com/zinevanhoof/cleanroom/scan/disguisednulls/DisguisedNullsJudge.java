package com.zinevanhoof.cleanroom.scan.disguisednulls;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.zinevanhoof.cleanroom.config.WorkerProperties;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.version.ColumnShape;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel.ResponseFormat;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The LLM's two questions about a column (any OpenAI-compatible server, configured with {@code spring.ai.openai.*};
 * locally llama.cpp), both answered in a JSON schema at temperature 0:
 * <ul>
 * <li>{@link #kind}: does it hold words (TEXT: names, categories, descriptions) or other values (OTHER: numbers,
 * dates, yes/no, codes)? Asked with its name and shapes.</li>
 * <li>{@link #placeholders}: which of the values it is shown stand for "no value"? It sees the column's shapes with
 * examples and candidates (a TEXT column's best values by the placeholder detector, and every column's SQL candidates:
 * frequent values, known markers, rare shapes), and lists only the placeholders; the schema allows nothing but the
 * values shown, so it cannot misspell or invent one.</li>
 * </ul>
 * The answers are a suggestion: the user reviews them before anything changes.
 */
@Component
class DisguisedNullsJudge {

	/**
	 * Got every column of a 24-column test set right, about 0.4 s per column (an earlier experiment, no longer in the
	 * repository).
	 */
	private static final String KIND_SYSTEM = """
			You decide whether one column of a table holds text. You get the column name and its value shapes: each \
			value with upper-case letters as A, other letters as a and digits as 9, plus how often the shape occurs and \
			one example.

			TEXT: words written by people, such as names, cities, streets, categories, statuses, product names, \
			descriptions and comments.
			OTHER: numbers, amounts, percentages, dates, times, yes/no values, and codes or identifiers (postcodes, \
			phone numbers, IBANs, VAT numbers, UUIDs, barcodes, house numbers, one-letter codes).

			A column that mixes words with other values (for example notes where some cells hold a date or a number) \
			is TEXT when at least a third of its values are real words. Placeholder values like n/a, -, ?, onbekend, \
			0000-00-00 do not count as words, however often they occur. If unsure, answer TEXT.""";

	private static final String KIND_SCHEMA = """
			{"type": "object", "required": ["kind"], "additionalProperties": false,
			 "properties": {"kind": {"type": "string", "enum": ["TEXT", "OTHER"]}}}""";

	/** Reranking the detector's top 30 this way raised the AP on held-out columns from 0.891 to 0.937 (detector/llm_rerank.py). */
	private static final String PLACEHOLDER_SYSTEM = """
			You review one column of a tabular dataset. Some cells hold a placeholder that means "no value" instead of \
			a real value: for example n/a, -, ?, none, unknown, onbekend, 0000-00-00, a sentinel number such as 999 \
			or -1 in a column where it cannot be a real measurement, or a sentinel date such as 9999-12-31, 1900-01-01 \
			or 1970-01-01 standing for "unknown" or "never".

			You get the column's name, type and row count, its most common value shapes with example values, and \
			candidate values. A shape is the value with every upper-case letter written as A, every other \
			letter as a and every digit as 9; other characters are kept. A value whose shape differs from the column's \
			usual shapes and that carries no information is likely a placeholder. Real categories, codes, names and \
			numbers are not placeholders, even when they are rare or short.

			List every value shown (a candidate or a shape's example) that is a placeholder, copied exactly as given, \
			most certain first. List no real values; an empty list is fine.""";

	enum Kind {
		TEXT, OTHER
	}

	/** What the model is shown for {@link #kind}: per shape [shape, count, one example]. */
	record KindQuestion(String column, List<List<Object>> shapes) {
	}

	/** What the model is shown for {@link #placeholders}. */
	record Question(String column, String type, long rows, List<QuestionShape> commonShapes, List<QuestionCandidate> candidates) {
	}

	record QuestionShape(String shape, long count, List<String> examples) {
	}

	/** @param count cells with this value */
	record QuestionCandidate(String value, long count, String shape) {
	}

	private final ChatClient chat;

	private final JsonMapper json;

	private final WorkerProperties properties;

	DisguisedNullsJudge(ChatClient.Builder chat, JsonMapper json, WorkerProperties properties) {
		this.chat = chat.build();
		this.json = json;
		this.properties = properties;
	}

	/**
	 * @throws RuntimeException when the model cannot be reached or gives no usable answer
	 */
	Kind kind(LakeColumn column, List<ColumnShape> columnShapes) {
		int maxLength = properties.disguisedNulls().maxValueLength();
		List<List<Object>> shapes = new ArrayList<>();
		for (ColumnShape shape : columnShapes) {
			String example = shape.getExamples().isEmpty() ? "" : shape.getExamples().getFirst();
			shapes.add(List.of(cut(shape.getShape(), maxLength), shape.getCount(), cut(example, maxLength)));
		}
		JsonNode answer = ask(KIND_SYSTEM, KIND_SCHEMA, new KindQuestion(column.name(), shapes), 20);
		return Kind.valueOf(answer.required("kind").asString());
	}

	/**
	 * @param rowCount   the version's rows
	 * @param shapes     the column's shapes to show, most common first; their examples may be listed
	 * @param candidates values to show besides the shapes' examples (detector and SQL candidates); may be empty
	 * @return the values the model calls placeholders, most certain first; only values that were shown
	 * @throws RuntimeException when the model cannot be reached or gives no usable answer
	 */
	List<String> placeholders(LakeColumn column, long rowCount, List<ColumnShape> shapes,
			List<QuestionCandidate> candidates) {
		int maxLength = properties.disguisedNulls().maxValueLength();
		Set<String> shown = new LinkedHashSet<>();
		List<QuestionShape> questionShapes = new ArrayList<>();
		for (ColumnShape shape : shapes) {
			List<String> examples = shape.getExamples().stream().filter(v -> v.length() <= maxLength).toList();
			questionShapes.add(new QuestionShape(cut(shape.getShape(), maxLength), shape.getCount(), examples));
			shown.addAll(examples);
		}
		candidates.forEach(candidate -> shown.add(candidate.value()));
		if (shown.isEmpty())
			return List.of();

		String schema = json.writeValueAsString(Map.of("type", "object", "required", List.of("placeholders"),
				"additionalProperties", false, "properties",
				Map.of("placeholders", Map.of("type", "array", "items", Map.of("type", "string", "enum", shown)))));
		Question question = new Question(column.name(), column.type(), rowCount, questionShapes,
				candidates);
		JsonNode listed = ask(PLACEHOLDER_SYSTEM, schema, question, 1024).required("placeholders");
		Set<String> placeholders = new LinkedHashSet<>();
		for (JsonNode value : listed)
			if (shown.contains(value.asString()))
				placeholders.add(value.asString());
		return List.copyOf(placeholders);
	}

	private JsonNode ask(String system, String schema, Object question, int maxTokens) {
		OpenAiChatOptions.Builder options = OpenAiChatOptions.builder()
			.temperature(0.0)
			.maxTokens(maxTokens)
			.responseFormat(ResponseFormat.builder().type(ResponseFormat.Type.JSON_SCHEMA).jsonSchema(schema).build());
		if (properties.disguisedNulls().disableThinking())
			// llama.cpp passes these to the chat template; Qwen-style templates then skip the thinking phase.
			options.extraBody(Map.of("chat_template_kwargs", Map.of("enable_thinking", false)));
		String answer = chat.prompt()
			.system(system)
			.user(json.writeValueAsString(question))
			.options(options)
			.call()
			.content();
		if (answer == null || answer.isBlank())
			throw new IllegalStateException("The model gave an empty answer");
		return json.readTree(answer);
	}

	private static String cut(String value, int maxLength) {
		return value.length() <= maxLength ? value : value.substring(0, maxLength) + "…";
	}

}
