package com.zinevanhoof.cleanroom.duckdb;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;


/**
 * Replaces all rows of a lake table (DELETE + INSERT in one action commit), for actions that change which rows there
 * are: restore, and later e.g. removing duplicates. Deleting single rows would leave gaps in the rowids, while a
 * version's rows must have consecutive ones ({@link LakeTable#snapshot}); inserted rows get new consecutive rowids
 * in the order they were staged. The table keeps its history, so earlier versions stay readable at their snapshots.
 * <p>
 * Stage the rows with {@link #stage} before {@link LakeCommits#commit}, then call {@link #replace} inside it, with the
 * commit wrapped in {@link DuckDbSession#singleThreaded}: with several threads DuckLake can write the rows out of
 * staged order, which gives them their rowids out of order.
 */
public final class LakeRewrite {

	/** The staged rows, a table in the job's local DuckDB. */
	private static final String STAGED = "rewrite_rows";

	private LakeRewrite() {
	}

	/**
	 * Copies the rows the table should get into the job's local DuckDB. This happens before the commit: inside the
	 * transaction, reading the lake table (even at an older snapshot) would see the DELETE.
	 *
	 * @param rows a query with the table's columns in order, sorted the way the rows should stay, e.g.
	 *             {@code SELECT * FROM <table at snapshot> ORDER BY rowid}
	 */
	public static void stage(DuckDbSession session, String rows) throws SQLException {
		session.execute("CREATE OR REPLACE TABLE " + STAGED + " AS " + rows);
	}

	/** Inside the commit: replaces the table's rows with the staged ones, in staged order; returns how many there are. */
	public static long replace(Connection connection, LakeTable table) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.executeUpdate("DELETE FROM " + table.sql());
			return statement.executeUpdate("INSERT INTO " + table.sql() + " SELECT * FROM " + STAGED + " ORDER BY rowid");
		}
	}

}
