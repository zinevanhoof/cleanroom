package com.zinevanhoof.cleanroom.duckdb;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** UPDATEs that actions run inside their commit ({@link LakeCommits#commit}). */
public final class LakeUpdates {

	private LakeUpdates() {
	}

	/**
	 * Sets a column's cells to NULL where its trimmed (VARCHAR) or string value is one of {@code values}, and, with
	 * {@code blanks}, where a VARCHAR value is empty after trimming. One UPDATE.
	 *
	 * @return the number of cells set to NULL
	 */
	public static long setNull(Connection connection, LakeTable table, LakeColumn column, List<String> values,
			boolean blanks) throws SQLException {
		return update(connection, table, column, "NULL", null, values, blanks);
	}

	/**
	 * Sets the same cells as {@link #setNull} to {@code replacement}, cast to the column's type when it is not VARCHAR
	 * (the UPDATE fails when it does not cast). One UPDATE.
	 *
	 * @return the number of cells replaced
	 */
	public static long replace(Connection connection, LakeTable table, LakeColumn column, List<String> values,
			boolean blanks, String replacement) throws SQLException {
		return update(connection, table, column, column.isText() ? "?" : "CAST(? AS " + column.type() + ")", replacement,
				values, blanks);
	}

	/**
	 * @param value     the SQL the cells are set to, with at most one {@code ?} for {@code parameter}
	 * @param parameter bound to the {@code ?} in {@code value}; null when it has none
	 */
	private static long update(Connection connection, LakeTable table, LakeColumn column, String value,
			String parameter, List<String> values, boolean blanks) throws SQLException {
		List<String> conditions = new ArrayList<>();
		if (!values.isEmpty())
			conditions.add(column.textSql() + " IN (" + String.join(", ", values.stream().map(v -> "?").toList()) + ")");
		if (blanks && column.isText())
			conditions.add("trim(" + column.sql() + ") = ''");
		if (conditions.isEmpty())
			return 0;
		try (PreparedStatement update = connection.prepareStatement("UPDATE %s SET %s = %s WHERE %s IS NOT NULL AND (%s)"
			.formatted(table.sql(), column.sql(), value, column.sql(), String.join(" OR ", conditions)))) {
			int index = 1;
			if (parameter != null)
				update.setString(index++, parameter);
			for (String v : values)
				update.setString(index++, v);
			return update.executeUpdate();
		}
	}

}
