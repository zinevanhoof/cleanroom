package com.zinevanhoof.cleanroom.duckdb;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Which cells of one column an action or a preview works on: a SQL condition on a row of the lake table with its
 * parameters, bound in order. Built from an action's input parts and combined with {@link #anyOf}.
 *
 * @param sql        a boolean SQL expression with {@code ?} for each of {@code parameters}
 * @param parameters bound as strings ({@link String}) or numbers ({@link Long})
 */
public record CellMatch(String sql, List<Object> parameters) {

	/** Every cell of the column. */
	public static CellMatch all() {
		return new CellMatch("TRUE", List.of());
	}

	/**
	 * Cells whose trimmed (VARCHAR) or string value is one of {@code values}, and, with {@code blanks}, VARCHAR cells
	 * that are empty after trimming. Never NULL cells.
	 */
	public static CellMatch values(LakeColumn column, List<String> values, boolean blanks) {
		List<String> conditions = new ArrayList<>();
		if (!values.isEmpty())
			conditions.add(column.textSql() + " IN (" + String.join(", ", values.stream().map(v -> "?").toList()) + ")");
		if (blanks && column.isText())
			conditions.add("trim(" + column.sql() + ") = ''");
		if (conditions.isEmpty())
			return new CellMatch("FALSE", List.of());
		return new CellMatch("(%s IS NOT NULL AND (%s))".formatted(column.sql(), String.join(" OR ", conditions)),
				List.copyOf(values));
	}

	/** Rows by rowid, both ends included. */
	public static CellMatch rowids(long from, long to) {
		return new CellMatch("rowid BETWEEN ? AND ?", List.of(from, to));
	}

	/** Cells any of the matches select. */
	public static CellMatch anyOf(List<CellMatch> matches) {
		if (matches.size() == 1)
			return matches.getFirst();
		if (matches.stream().anyMatch(match -> match.sql().equals("TRUE")))
			return all();
		List<Object> parameters = new ArrayList<>();
		matches.forEach(match -> parameters.addAll(match.parameters()));
		return new CellMatch("(" + String.join(" OR ", matches.stream().map(CellMatch::sql).toList()) + ")", parameters);
	}

	/**
	 * Binds the parameters from {@code index} on.
	 *
	 * @return the index after the last one bound
	 */
	public int bind(PreparedStatement statement, int index) throws SQLException {
		for (Object parameter : parameters) {
			if (parameter instanceof Long number)
				statement.setLong(index++, number);
			else
				statement.setString(index++, (String) parameter);
		}
		return index;
	}

}
