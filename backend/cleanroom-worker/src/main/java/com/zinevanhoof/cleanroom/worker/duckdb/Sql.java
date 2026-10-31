package com.zinevanhoof.cleanroom.worker.duckdb;

/** Quoting for the few places DuckDB cannot take bind parameters (identifiers, CREATE SECRET, ATTACH, SET). */
public final class Sql {

	private Sql() {
	}

	/** A double-quoted identifier, safe for any column name a file may contain. */
	public static String identifier(String name) {
		return '"' + name.replace("\"", "\"\"") + '"';
	}

	/** A single-quoted string literal. Only for trusted configuration values. */
	public static String literal(String value) {
		return '\'' + value.replace("'", "''") + '\'';
	}

}
