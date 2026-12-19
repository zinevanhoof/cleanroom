package com.zinevanhoof.cleanroom.scan.disguisednulls;

import static com.zinevanhoof.cleanroom.lake.Sql.literal;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.zinevanhoof.cleanroom.config.WorkerProperties;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import org.springframework.stereotype.Component;

/**
 * Reads a column's distinct values for the scan job: all of them (most frequent first) into a placeholder detector
 * request, a few by their place in that order, or the counts of a few. Also holds the research corpus's rule for "is this a text column", used when the
 * LLM cannot tell (detector/textcheck.py; on content rather than type, since every CSV column is VARCHAR): see
 * {@link WorkerProperties.Detector}. Values are compared trimmed (VARCHAR) or in their string form, as
 * {@link DisguisedNullsCandidateFinder} and the null replacement do.
 */
@Component
class TextColumnReader {

	/** Distinct values (trimmed, blanks left out) with their counts. */
	private static final String COUNTED = """
			WITH counted AS (
			       SELECT v, count(*) AS n FROM (SELECT %1$s AS v FROM %2$s)
			       WHERE v IS NOT NULL AND v <> '' GROUP BY v)
			""";

	/** Filled cells, distinct values, and how many of those are words. */
	private static final String MEASURE = COUNTED + """
			   , measured AS (
			       SELECT n,
			              length(regexp_replace(v, '[^\\p{L}]', '', 'g')) AS letters,
			              length(replace(v, ' ', '')) AS chars,
			              (contains(v, '_') AND NOT contains(v, ' ')) OR regexp_matches(v, '\\p{Ll}\\p{Lu}') AS code
			       FROM counted)
			SELECT coalesce(sum(n), 0) AS filled, count(*) AS distinct_values,
			       count(*) FILTER (WHERE letters >= 2 AND letters >= 0.8 * chars AND NOT code) AS words
			FROM measured""";

	/** Every distinct value, most frequent first: its index in a {@link TextColumn} is its place in this order. */
	private static final String ALL = COUNTED + """
			SELECT v, n FROM counted ORDER BY n DESC, v""";

	/** Values by their index in that order. */
	private static final String AT = COUNTED + """
			SELECT i, v, n, value_shape(v) AS shape
			FROM (SELECT v, n, row_number() OVER (ORDER BY n DESC, v) - 1 AS i FROM counted)
			WHERE i IN (%3$s)""";

	private static final String SOME = COUNTED + """
			SELECT v, n, value_shape(v) AS shape FROM counted WHERE v IN (%3$s)""";

	private final WorkerProperties.Detector settings;

	TextColumnReader(WorkerProperties properties) {
		this.settings = properties.detector();
	}

	/**
	 * A column as written into a detector request. Its values are indexed by their place in it: every distinct value
	 * (trimmed, blanks left out), most frequent first, equal counts in value order.
	 *
	 * @param size    how many values were written
	 * @param tooLong the indexes of values too long to show the LLM
	 * @param watched index and value of the values asked to be watched that occur
	 */
	record TextColumn(int size, BitSet tooLong, Map<Integer, String> watched) {
	}

	/** How many cells hold a value, and its shape. */
	record Counted(long count, String shape) {
	}

	/** A value found by its index in a {@link TextColumn}, with its count and shape. */
	record Indexed(String value, long count, String shape) {
	}

	/**
	 * The corpus rule, for when the LLM cannot classify the column.
	 *
	 * @param table the table at the scan's base version
	 * @return whether it is a VARCHAR column with enough filled cells, most of whose distinct values are words
	 */
	boolean isText(DuckDbSession session, String table, LakeColumn column) throws SQLException {
		if (!column.isText())
			return false;
		try (PreparedStatement statement = session.connection()
			.prepareStatement(MEASURE.formatted(column.textSql(), table));
				ResultSet result = statement.executeQuery()) {
			result.next();
			long filled = result.getLong("filled");
			long distinct = result.getLong("distinct_values");
			long words = result.getLong("words");
			return filled >= settings.minFilled() && words >= settings.minWordShare() * distinct;
		}
	}

	/**
	 * Writes every distinct value of a column into a detector request (the result set streams, so the column is never
	 * in memory).
	 *
	 * @param table          the table at the scan's base version
	 * @param position       the column's position in the request
	 * @param watch          values whose index to note (trimmed or string forms, as {@link #count} takes them)
	 * @param maxValueLength values longer than this are noted as too long
	 */
	TextColumn write(DuckDbSession session, String table, LakeColumn column, PlaceholderDetector.Request request,
			int position, Set<String> watch, int maxValueLength) throws SQLException {
		BitSet tooLong = new BitSet();
		Map<Integer, String> watched = new HashMap<>();
		int index = 0;
		try (PreparedStatement statement = session.connection()
			.prepareStatement(ALL.formatted(column.textSql(), table));
				ResultSet result = statement.executeQuery()) {
			while (result.next()) {
				String value = result.getString("v");
				request.value(position, value, result.getLong("n"));
				if (value.length() > maxValueLength)
					tooLong.set(index);
				if (watch.contains(value))
					watched.put(index, value);
				index++;
			}
		}
		return new TextColumn(index, tooLong, watched);
	}

	/**
	 * @param table   the table at the scan's base version
	 * @param indexes places in the column's {@link TextColumn} order
	 * @return per index that exists, its value, count and shape
	 */
	Map<Integer, Indexed> at(DuckDbSession session, String table, LakeColumn column, Collection<Integer> indexes)
			throws SQLException {
		Map<Integer, Indexed> found = new HashMap<>();
		if (indexes.isEmpty())
			return found;
		String in = indexes.stream().distinct().map(String::valueOf).collect(Collectors.joining(", "));
		try (PreparedStatement statement = session.connection()
			.prepareStatement(AT.formatted(column.textSql(), table, in));
				ResultSet result = statement.executeQuery()) {
			while (result.next())
				found.put(result.getInt("i"),
						new Indexed(result.getString("v"), result.getLong("n"), result.getString("shape")));
		}
		return found;
	}

	/**
	 * @param table  the table at the scan's base version
	 * @param values trimmed (VARCHAR) or string forms
	 * @return per value that occurs, its count and shape; values that do not occur are left out
	 */
	Map<String, Counted> count(DuckDbSession session, String table, LakeColumn column, Collection<String> values)
			throws SQLException {
		Map<String, Counted> counted = new HashMap<>();
		if (values.isEmpty())
			return counted;
		String in = values.stream().distinct().map(v -> literal(v)).collect(Collectors.joining(", "));
		try (PreparedStatement statement = session.connection()
			.prepareStatement(SOME.formatted(column.textSql(), table, in));
				ResultSet result = statement.executeQuery()) {
			while (result.next())
				counted.put(result.getString("v"), new Counted(result.getLong("n"), result.getString("shape")));
		}
		return counted;
	}

}
