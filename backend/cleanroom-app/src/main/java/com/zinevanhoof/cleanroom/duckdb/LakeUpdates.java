package com.zinevanhoof.cleanroom.duckdb;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

import org.jspecify.annotations.Nullable;

/** UPDATEs that actions run inside their commit ({@link LakeCommits#commit}). */
public final class LakeUpdates {

	private LakeUpdates() {
	}

	/**
	 * What cells are set to.
	 *
	 * @param sql       the SQL value, with at most one {@code ?} for {@code parameter}, e.g. {@code NULL},
	 *                  {@code ''} or {@code CAST(? AS BIGINT)}
	 * @param parameter bound to the {@code ?} in {@code sql}; null when it has none
	 */
	public record SqlValue(String sql, @Nullable String parameter) {

		public static final SqlValue NULL = new SqlValue("NULL", null);

		public static final SqlValue BLANK = new SqlValue("''", null);

		/** {@code text}, cast to the column's type when it is not VARCHAR (the UPDATE fails when it does not cast). */
		public static SqlValue text(LakeColumn column, String text) {
			return new SqlValue(column.isText() ? "?" : "CAST(? AS " + column.type() + ")", text);
		}

		/** The condition that a cell does not have this value yet, so cells that already have it are not counted. */
		public CellMatch differs(LakeColumn column) {
			return new CellMatch("%s IS DISTINCT FROM %s".formatted(column.sql(), sql),
					parameter == null ? List.of() : List.of(parameter));
		}
	}

	/**
	 * Sets the column's matching cells that do not have {@code value} yet to it. One UPDATE.
	 *
	 * @return the number of cells changed
	 */
	public static long set(Connection connection, LakeTable table, LakeColumn column, CellMatch match, SqlValue value)
			throws SQLException {
		CellMatch differs = value.differs(column);
		try (PreparedStatement update = connection.prepareStatement("UPDATE %s SET %s = %s WHERE %s AND %s"
			.formatted(table.sql(), column.sql(), value.sql(), match.sql(), differs.sql()))) {
			int index = 1;
			if (value.parameter() != null)
				update.setString(index++, value.parameter());
			index = match.bind(update, index);
			differs.bind(update, index);
			return update.executeUpdate();
		}
	}

}
