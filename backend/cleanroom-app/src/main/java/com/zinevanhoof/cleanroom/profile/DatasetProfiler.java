package com.zinevanhoof.cleanroom.profile;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import com.zinevanhoof.cleanroom.config.WorkerProperties;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import com.zinevanhoof.cleanroom.version.ColumnProfile.Shape;
import com.zinevanhoof.cleanroom.version.ColumnProfile.ValueCluster;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Profiles the columns of a lake table's latest version: counts, samples, value shapes, and spelling-variant clusters
 * for categorical text columns. Types are not guessed; each column keeps the type it has in the lake.
 */
@Component
@RequiredArgsConstructor
public class DatasetProfiler {

	/**
	 * {@code c} is the column. Blanks (non-null, empty after trimming) only exist in text columns; nested values are
	 * compared in their string form, since not every nested type supports DISTINCT.
	 */
	private static final String STATS = """
			SELECT count(*) FILTER (WHERE c IS NULL) AS null_count,
			       %3$s AS blank_count,
			       count(DISTINCT %4$s) AS distinct_count
			FROM (SELECT %1$s AS c FROM %2$s)""";

	private static final String SAMPLES = """
			SELECT s FROM (SELECT CAST(%1$s AS VARCHAR) AS s FROM %2$s)
			WHERE s IS NOT NULL %3$s
			GROUP BY s ORDER BY count(*) DESC, s LIMIT 5""";

	/**
	 * Values (trimmed text, or the string form) grouped by {@code value_shape} (see DuckDbSessions); per shape its
	 * value count, distinct values and most common values; {@code shape_count} is computed before the LIMIT.
	 * <p>
	 * Examples are only collected for the shapes that are kept. A column can have a shape per value (UUIDs mix hex
	 * letters and digits), and a list per shape cannot spill to disk, so collecting them for every shape ran out of
	 * DuckDB memory; plain sums and the window's sort can spill.
	 */
	private static final String SHAPES = """
			WITH valued AS MATERIALIZED (
			       SELECT v, value_shape(v) AS shape, count(*) AS n FROM (SELECT %1$s AS v FROM %2$s)
			       WHERE v IS NOT NULL AND v <> '' GROUP BY v),
			     kept AS (
			       SELECT shape, sum(n) AS total, count(*) AS distinct_values, count(*) OVER () AS shape_count
			       FROM valued GROUP BY shape ORDER BY total DESC, shape LIMIT ?),
			     examples AS (
			       SELECT shape, v, n FROM valued SEMI JOIN kept USING (shape)
			       QUALIFY row_number() OVER (PARTITION BY shape ORDER BY n DESC, v) <= ?)
			SELECT kept.shape, total, distinct_values, list(v ORDER BY n DESC, v) AS examples, shape_count
			FROM kept JOIN examples USING (shape)
			GROUP BY ALL ORDER BY total DESC, kept.shape""";

	private final WorkerProperties properties;

	private final ValueClusterer clusterer;

	/** Reports progress as (columns done, total columns). */
	public interface Progress {

		void columnsProfiled(int done, int total);

	}

	/**
	 * @param columns  the columns to profile
	 * @param rowCount the table's rows
	 * @return one profile per given column, in the same order
	 */
	public List<ColumnProfile> profile(DuckDbSession session, LakeTable table, List<LakeColumn> columns, long rowCount,
			Progress progress) throws SQLException {
		List<ColumnProfile> profiles = new ArrayList<>();
		for (LakeColumn column : columns) {
			profiles.add(profileColumn(session, table, column, rowCount));
			progress.columnsProfiled(profiles.size(), columns.size());
		}
		return profiles;
	}

	private ColumnProfile profileColumn(DuckDbSession session, LakeTable table, LakeColumn column, long rowCount)
			throws SQLException {
		String blanks = column.isText() ? "count(*) FILTER (WHERE c IS NOT NULL AND trim(c) = '')" : "0";
		String distinct = column.isNested() ? "CAST(c AS VARCHAR)" : "c";
		long nullCount;
		long blankCount;
		long distinctCount;
		try (PreparedStatement statement = session.connection()
			.prepareStatement(STATS.formatted(column.sql(), table.sql(), blanks, distinct));
				ResultSet stats = statement.executeQuery()) {
			stats.next();
			nullCount = stats.getLong("null_count");
			blankCount = stats.getLong("blank_count");
			distinctCount = stats.getLong("distinct_count");
		}

		List<Shape> shapes = new ArrayList<>();
		long shapeCount = column.isNested() ? 0 : shapes(session, table, column, shapes);

		WorkerProperties.Clustering clustering = properties.clustering();
		long valueCount = rowCount - nullCount - blankCount;
		List<ValueCluster> clusters = column.isText() && distinctCount <= clustering.maxDistinct()
				&& distinctCount <= clustering.maxDistinctRatio() * valueCount
						? clusterer.clusters(session, table.sql(), column.sql()) : List.of();

		return new ColumnProfile(column.position(), nullCount, blankCount, distinctCount,
				samples(session, table, column), shapes, shapeCount, clusters);
	}

	/** Adds the column's most common shapes and returns how many distinct shapes it has. */
	private long shapes(DuckDbSession session, LakeTable table, LakeColumn column, List<Shape> into) throws SQLException {
		WorkerProperties.Shapes config = properties.shapes();
		long shapeCount = 0;
		try (PreparedStatement statement = session.connection().prepareStatement(SHAPES.formatted(column.textSql(), table.sql()))) {
			statement.setInt(1, config.maxShapes());
			statement.setInt(2, config.examplesPerShape());
			try (ResultSet result = statement.executeQuery()) {
				while (result.next()) {
					into.add(new Shape(result.getString("shape"), result.getLong("total"), result.getLong("distinct_values"),
							strings(result.getArray("examples"))));
					shapeCount = result.getLong("shape_count");
				}
			}
		}
		return shapeCount;
	}

	private static List<String> samples(DuckDbSession session, LakeTable table, LakeColumn column) throws SQLException {
		List<String> samples = new ArrayList<>();
		String notBlank = column.isText() ? "AND trim(s) <> ''" : "";
		try (PreparedStatement statement = session.connection()
			.prepareStatement(SAMPLES.formatted(column.sql(), table.sql(), notBlank));
				ResultSet result = statement.executeQuery()) {
			while (result.next())
				samples.add(result.getString(1));
		}
		return samples;
	}

	/** A DuckDB LIST of VARCHAR. */
	static List<String> strings(Array array) throws SQLException {
		return Arrays.stream((Object[]) array.getArray()).map(Objects::toString).toList();
	}

}
