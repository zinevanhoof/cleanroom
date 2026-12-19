package com.zinevanhoof.cleanroom.scan.disguisednulls;

import static com.zinevanhoof.cleanroom.lake.Sql.literal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import com.zinevanhoof.cleanroom.config.WorkerProperties;
import com.zinevanhoof.cleanroom.scan.disguisednulls.DisguisedNullsScanResult.Candidate;
import com.zinevanhoof.cleanroom.scan.disguisednulls.DisguisedNullsScanResult.Verdict;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Finds values in a column that may be placeholders for "no value", using their shapes. Deliberately generous: the
 * LLM and then the user decide. A value is a candidate when it is short enough and
 * <ul>
 * <li>has no letter or digit at all ({@code -}, {@code ?}, {@code .});</li>
 * <li>has a rare shape in a column that has a usual one ({@code a/a} among {@code 9999-99-99} dates);</li>
 * <li>is one of the column's most frequent repeated values ({@code unknown}, {@code 999});</li>
 * <li>or is a known marker: one of the ~4,400 spellings in {@code placeholder-markers.txt} (the research corpus's
 * placeholders, written by detector/export_markers.py) or of {@code cleanroom.worker.disguised-nulls.markers}, compared on
 * {@code marker_key}: for a value with a letter lower-case, without accents and without anything but letters and
 * digits ({@code N.v.t.} = {@code nvt}, {@code [nog te bepalen]} = {@code Nog te bepalen}), else lower-cased as it is
 * ({@code -1} stays {@code -1}). Keys shorter than 3 characters are not used, except a few abbreviations (two-letter
 * keys are often codes such as {@code BR} or {@code NZ});</li>
 * <li>or is a typo of a known marker: its key at most {@code fuzzyMarkerDistance} (1) edits from a marker key, both
 * at least {@code fuzzyMarkerMinLength} (6) characters and both with a letter (a different digit is a different date
 * or number, not a typo: {@code 1980-01-01} is no {@code 1900-01-01}), by Damerau-Levenshtein, so a swap of two
 * neighbouring letters counts as one edit ({@code onebkend}, {@code unbekannnt}). Measured in
 * detector/fuzzy_markers.py: 96% of the corpus's generated typos, about 0.03% of real values (a few extra
 * candidates in ~4% of columns, e.g. {@code Almere} for the marker {@code altere}), 15 ms for a 5,000-value
 * column.</li>
 * </ul>
 * At most {@code maxCandidates} are kept, by the strength of their evidence and then by count: values without a letter
 * or digit and exact markers first, then the most frequent values ({@code topValues}, so a handful), then rare shapes,
 * then typos of markers. Ordering by count alone let a big column's many near-misses that occur twice (one edit from
 * a marker such as {@code delete}: {@code delite}, {@code delote}) push out a real marker that occurs once.
 * <p>
 * Values are compared trimmed (VARCHAR) or in their string form (other types), as the null replacement does. Call
 * {@link #prepare} once per session before {@link #find}.
 */
@Component
class DisguisedNullsCandidateFinder {

	static final String MARKER_KEY_MACRO = """
			CREATE OR REPLACE TEMP MACRO marker_key(v) AS
			CASE WHEN regexp_matches(v, '\\p{L}') THEN regexp_replace(strip_accents(lower(v)), '[^\\p{L}\\p{N}]', '', 'g')
			     ELSE lower(v) END""";

	/** Two-letter keys that are kept: n/a, niet bekend, no data / non déterminé, nomen nescio, niet vermeld. */
	private static final String SHORT_KEYS = "'na', 'nb', 'nd', 'nn', 'nv'";

	/** The key itself and every key with one character removed. */
	static final String DELETIONS_MACRO = """
			CREATE OR REPLACE TEMP MACRO deletions(k) AS
			list_distinct(list_prepend(k, list_transform(range(1, length(k) + 1), lambda i: k[:i - 1] || k[i + 1:])))""";

	/**
	 * {@code counted}: distinct values with their counts. {@code shaped}: with their shape and marker key.
	 * {@code fuzzy}: values (short enough to be candidates, with a letter) whose key is within {@code %3$d} edits of a
	 * marker key, both keys at least {@code %4$d} characters ({@code damerau_levenshtein}: inserting, deleting or
	 * changing a character, or swapping two neighbouring ones, is one edit). Comparing every key with every marker key
	 * of about its length took minutes for a column of a million distinct keys (350 million pairs), so only pairs that
	 * share a deletion variant are measured ({@code %6$s}: the key with up to {@code %3$d} characters removed; see
	 * {@code placeholder_marker_variant}). Keys within k edits always share one, so no typo is missed.
	 * {@code stats}: per shape, its values and distinct values. {@code totals}: all values, and the most common shape's
	 * values. {@code judged}: per value its strongest evidence (0 = strongest), null when it is no candidate.
	 */
	private static final String CANDIDATES = """
			WITH counted AS (
			       SELECT v, count(*) AS n FROM (SELECT %1$s AS v FROM %2$s)
			       WHERE v IS NOT NULL AND v <> '' GROUP BY v),
			     shaped AS (SELECT v, n, value_shape(v) AS shape, marker_key(v) AS mkey FROM counted),
			     fuzzy_eligible AS (
			       SELECT v, mkey FROM shaped
			       WHERE length(v) <= %5$d AND length(mkey) >= %4$d AND regexp_matches(v, '\\p{L}')),
			     near AS (
			       SELECT DISTINCT k.mkey
			       FROM (SELECT mkey, unnest(%6$s) AS variant FROM (SELECT DISTINCT mkey FROM fuzzy_eligible)) k
			       JOIN placeholder_marker_variant m USING (variant)
			       WHERE damerau_levenshtein(k.mkey, m.key) <= %3$d),
			     fuzzy AS (SELECT DISTINCT v FROM fuzzy_eligible SEMI JOIN near USING (mkey)),
			     stats AS (SELECT shape, sum(n) AS shape_n, count(*) AS shape_values FROM shaped GROUP BY shape),
			     totals AS (SELECT sum(shape_n) AS total, max(shape_n) AS top_shape_n FROM stats),
			     ranked AS (
			       SELECT shaped.*, stats.shape_n, stats.shape_values, row_number() OVER (ORDER BY n DESC, v) AS rank
			       FROM shaped JOIN stats USING (shape)),
			     judged AS (
			       SELECT v, n, shape,
			              CASE WHEN NOT regexp_matches(v, '[\\p{L}\\p{N}]') OR mkey IN (SELECT key FROM placeholder_marker) THEN 0
			                   WHEN rank <= ? AND n > 1 THEN 1
			                   WHEN shape_n < ? * total AND shape_values <= ? AND top_shape_n >= ? * total THEN 2
			                   WHEN v IN (SELECT v FROM fuzzy) THEN 3 END AS evidence
			       FROM ranked, totals
			       WHERE length(v) <= ?)
			SELECT v, n, shape FROM (
			  SELECT v, n, shape FROM judged WHERE evidence IS NOT NULL ORDER BY evidence, n DESC, v LIMIT ?)
			ORDER BY n DESC, v""";

	private final WorkerProperties properties;

	/**
	 * Creates the temp table {@code placeholder_marker(key, len, letters)}; the spellings as one VALUES list, built
	 * once.
	 */
	private final String createMarkers;

	DisguisedNullsCandidateFinder(WorkerProperties properties) throws IOException {
		this.properties = properties;
		Set<String> spellings = new LinkedHashSet<>();
		try (InputStream in = new ClassPathResource("placeholder-markers.txt").getInputStream()) {
			new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().map(String::strip)
				.filter(line -> !line.isEmpty()).forEach(spellings::add);
		}
		properties.disguisedNulls().markers().stream().map(String::strip).filter(m -> !m.isEmpty()).forEach(spellings::add);
		this.createMarkers = """
				CREATE OR REPLACE TEMP TABLE placeholder_marker AS
				SELECT key, length(key) AS len, regexp_matches(key, '\\p{L}') AS letters FROM (
				  SELECT DISTINCT marker_key(v) AS key FROM (VALUES %s) spellings(v)
				  WHERE NOT regexp_matches(v, '\\p{L}') OR length(marker_key(v)) >= 3 OR marker_key(v) IN (%s))"""
			.formatted(spellings.stream().map(s -> "(" + literal(s) + ")").collect(Collectors.joining(", ")), SHORT_KEYS);
	}

	/**
	 * Creates {@code marker_key}, the table of known markers and {@code placeholder_marker_variant(variant, key)}: the
	 * deletion variants of the marker keys a typo can be measured against (at least {@code fuzzyMarkerMinLength}
	 * characters, with a letter), in this session.
	 */
	void prepare(DuckDbSession session) throws SQLException {
		WorkerProperties.DisguisedNulls config = properties.disguisedNulls();
		session.execute(MARKER_KEY_MACRO);
		session.execute(DELETIONS_MACRO);
		session.execute(createMarkers);
		session.execute("""
				CREATE OR REPLACE TEMP TABLE placeholder_marker_variant AS
				SELECT DISTINCT unnest(%s) AS variant, key FROM placeholder_marker WHERE len >= %d AND letters"""
			.formatted(variants("key", config.fuzzyMarkerDistance()), config.fuzzyMarkerMinLength()));
	}

	/**
	 * SQL for the list of {@code key} with up to {@code edits} characters removed, the key itself included. Two keys
	 * within {@code edits} edits (Damerau-Levenshtein) share such a variant: undoing an insertion, deletion or change,
	 * or a swap of neighbouring characters, takes at most one deletion on each side.
	 */
	static String variants(String key, int edits) {
		String list = "[" + key + "]";
		for (int i = 0; i < edits; i++)
			list = "list_distinct(flatten(list_transform(%s, lambda d: deletions(d))))".formatted(list);
		return list;
	}

	/**
	 * @param table the table at the scan's base version
	 * @return candidates (not judged yet), the {@code maxCandidates} with the strongest evidence, most frequent first;
	 *         none for nested and BOOLEAN columns
	 */
	List<Candidate> find(DuckDbSession session, String table, LakeColumn column) throws SQLException {
		if (column.isNested() || column.type().equals("BOOLEAN"))
			return List.of();
		WorkerProperties.DisguisedNulls config = properties.disguisedNulls();
		List<Candidate> candidates = new ArrayList<>();
		try (PreparedStatement statement = session.connection()
			.prepareStatement(CANDIDATES.formatted(column.textSql(), table, config.fuzzyMarkerDistance(),
					config.fuzzyMarkerMinLength(), config.maxCandidateLength(),
					variants("mkey", config.fuzzyMarkerDistance())))) {
			statement.setInt(1, config.topValues());
			statement.setDouble(2, config.rareShapeShare());
			statement.setInt(3, config.maxRareShapeValues());
			statement.setDouble(4, config.dominantShapeShare());
			statement.setInt(5, config.maxCandidateLength());
			statement.setInt(6, config.maxCandidates());
			try (ResultSet result = statement.executeQuery()) {
				while (result.next())
					candidates.add(new Candidate(result.getString("v"), result.getLong("n"), result.getString("shape"),
							Verdict.UNKNOWN, null, null));
			}
		}
		return candidates;
	}

}
