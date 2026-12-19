package com.zinevanhoof.cleanroom.storage;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import com.zinevanhoof.cleanroom.duckdb.CellMatch;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeSnapshot;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.lake.LakeConnections;
import com.zinevanhoof.cleanroom.lake.LakeSettings;
import lombok.extern.slf4j.Slf4j;
import org.duckdb.DuckDBConnection;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.stereotype.Component;

/**
 * Reads rows of a dataset version straight from the lake, a page at a time by rowid range ({@link #page}). One
 * in-memory DuckDB per API process has the DuckLake attached read-only; each read uses its own duplicate of that
 * connection. Attaching happens on first use and is retried when it fails (e.g. before any upload created the DuckLake
 * catalog). Versions are read by snapshot ({@code AT (VERSION => …)}), so a read is never affected by a worker writing
 * the next version.
 */
@Slf4j
@Component
public class LakeReader implements DisposableBean {

	private final LakeSettings settings;

	private DuckDBConnection lake;

	LakeReader(LakeProperties properties, JdbcConnectionDetails postgres) {
		this.settings = new LakeSettings(properties.s3Endpoint(), properties.s3Region(), properties.s3AccessKey(),
				properties.s3SecretKey(), properties.bucket(), postgres.getJdbcUrl(), postgres.getUsername(),
				postgres.getPassword(), properties.memoryLimit(), properties.threads(), null,
				properties.extensionDirectory());
	}

	/**
	 * Reads rows {@code offset} to {@code offset + limit} as a rowid range: a version's rows have consecutive rowids,
	 * so row n is rowid {@code firstRowId + n}. DuckDB then only reads the files and row groups holding those rows,
	 * where {@code ORDER BY rowid OFFSET} would sort the whole table.
	 *
	 * @param columns the columns to read, in order
	 * @return the rows in row-id order; each value in its string form, nested values as JSON-like text, NULL as null
	 */
	public List<List<String>> page(LakeTable table, LakeSnapshot snapshot, List<LakeColumn> columns, long offset, int limit)
			throws SQLException {
		String select = String.join(", ", columns.stream().map(column -> "CAST(" + column.sql() + " AS VARCHAR)").toList());
		String sql = "SELECT %s FROM %s WHERE rowid >= ? AND rowid < ? ORDER BY rowid"
			.formatted(select, table.sqlAt(snapshot.snapshotId()));
		List<List<String>> rows = new ArrayList<>();
		try (Connection connection = connection()) {
			long first = snapshot.firstRowId() + offset;
			try (PreparedStatement statement = connection.prepareStatement(sql)) {
				statement.setLong(1, first);
				statement.setLong(2, first + limit);
				try (ResultSet result = statement.executeQuery()) {
					while (result.next()) {
						List<String> row = new ArrayList<>(columns.size());
						for (int i = 1; i <= columns.size(); i++)
							row.add(result.getString(i));
						rows.add(row);
					}
				}
			}
		}
		return rows;
	}

	/**
	 * One column of a preview: the cells an input selects in it, and (with a value) which of those do not have the value
	 * yet, so would change.
	 */
	public record PreviewColumn(LakeColumn column, CellMatch match, @Nullable CellMatch differs) {
	}

	/**
	 * @param selected per column (in the order asked), how many cells the input selects
	 * @param changed  per column, how many of those would change; null for a column without {@code differs}
	 * @param samples  the first selected rows, in row order
	 * @param counts   per extra match asked for, how many rows it matches
	 */
	public record Preview(List<Long> selected, List<@Nullable Long> changed, List<SampleRow> samples, List<Long> counts) {
	}

	/**
	 * @param row   the row number in the version (from 0)
	 * @param cells the selected cells of the row, with their values in string form (NULL as null)
	 */
	public record SampleRow(long row, List<SampleCell> cells) {
	}

	public record SampleCell(int position, @Nullable String before) {
	}

	/**
	 * Counts the cells an input selects (and would change) per column, in one pass over the version, and reads the
	 * first {@code sampleRows} rows that have a selected cell.
	 *
	 * @param extra other matches to count in the same pass, e.g. one part of the input
	 */
	public Preview preview(LakeTable table, LakeSnapshot snapshot, List<PreviewColumn> columns, List<CellMatch> extra,
			int sampleRows) throws SQLException {
		if (columns.isEmpty())
			return new Preview(List.of(), List.of(), List.of(), extra.stream().map(match -> 0L).toList());
		String from = table.sqlAt(snapshot.snapshotId());
		List<String> counts = new ArrayList<>();
		List<CellMatch> countMatches = new ArrayList<>();
		for (PreviewColumn column : columns) {
			counts.add("count(*) FILTER (WHERE %s)".formatted(column.match().sql()));
			countMatches.add(column.match());
			if (column.differs() != null) {
				counts.add("count(*) FILTER (WHERE %s AND %s)".formatted(column.match().sql(), column.differs().sql()));
				countMatches.add(column.match());
				countMatches.add(column.differs());
			}
		}
		for (CellMatch match : extra) {
			counts.add("count(*) FILTER (WHERE %s)".formatted(match.sql()));
			countMatches.add(match);
		}
		List<Long> extraCounts = new ArrayList<>();
		List<Long> selected = new ArrayList<>();
		List<@Nullable Long> changed = new ArrayList<>();
		List<SampleRow> samples = new ArrayList<>();
		try (Connection connection = connection()) {
			try (PreparedStatement statement = connection.prepareStatement(
					"SELECT %s FROM %s".formatted(String.join(", ", counts), from))) {
				bind(statement, 1, countMatches);
				try (ResultSet result = statement.executeQuery()) {
					result.next();
					int index = 1;
					for (PreviewColumn column : columns) {
						selected.add(result.getLong(index++));
						changed.add(column.differs() == null ? null : result.getLong(index++));
					}
					for (int i = 0; i < extra.size(); i++)
						extraCounts.add(result.getLong(index++));
				}
			}
			List<String> select = new ArrayList<>(List.of("rowid - ?"));
			List<CellMatch> selectMatches = new ArrayList<>();
			for (PreviewColumn column : columns) {
				select.add("CAST(%s AS VARCHAR)".formatted(column.column().sql()));
				select.add(column.match().sql());
				selectMatches.add(column.match());
			}
			CellMatch any = CellMatch.anyOf(columns.stream().map(PreviewColumn::match).toList());
			try (PreparedStatement statement = connection.prepareStatement("SELECT %s FROM %s WHERE %s ORDER BY rowid LIMIT %d"
				.formatted(String.join(", ", select), from, any.sql(), sampleRows))) {
				statement.setLong(1, snapshot.firstRowId());
				int index = bind(statement, 2, selectMatches);
				any.bind(statement, index);
				try (ResultSet result = statement.executeQuery()) {
					while (result.next()) {
						List<SampleCell> cells = new ArrayList<>();
						for (int i = 0; i < columns.size(); i++)
							if (result.getBoolean(3 + 2 * i))
								cells.add(new SampleCell(columns.get(i).column().position(), result.getString(2 + 2 * i)));
						samples.add(new SampleRow(result.getLong(1), cells));
					}
				}
			}
		}
		return new Preview(selected, changed, samples, extraCounts);
	}

	private static int bind(PreparedStatement statement, int index, List<CellMatch> matches) throws SQLException {
		for (CellMatch match : matches)
			index = match.bind(statement, index);
		return index;
	}

	/**
	 * Whether {@code value} casts to the DuckDB type {@code type} (e.g. {@code BIGINT}, {@code DATE}); used to check a
	 * replacement before an action is queued. Runs on a fresh in-memory DuckDB without the lake, which a cast does not
	 * need.
	 *
	 * @param type a type name from a version's columns ({@code LakeColumn.type}), never user input
	 */
	public boolean castable(String value, String type) throws SQLException {
		try (Connection connection = DriverManager.getConnection("jdbc:duckdb:");
				PreparedStatement statement = connection.prepareStatement("SELECT TRY_CAST(? AS %s) IS NOT NULL".formatted(type))) {
			statement.setString(1, value);
			try (ResultSet result = statement.executeQuery()) {
				result.next();
				return result.getBoolean(1);
			}
		}
	}

	private synchronized Connection connection() throws SQLException {
		if (lake == null) {
			DuckDBConnection connection = (DuckDBConnection) DriverManager.getConnection("jdbc:duckdb:");
			try {
				LakeConnections.configure(connection, settings, true);
			}
			catch (SQLException | RuntimeException e) {
				connection.close();
				throw e;
			}
			lake = connection;
		}
		return lake.duplicate();
	}

	@Override
	public synchronized void destroy() throws SQLException {
		if (lake != null)
			lake.close();
	}

}
