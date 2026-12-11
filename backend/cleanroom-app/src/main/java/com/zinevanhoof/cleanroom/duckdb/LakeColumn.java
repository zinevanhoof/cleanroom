package com.zinevanhoof.cleanroom.duckdb;

import static com.zinevanhoof.cleanroom.lake.Sql.identifier;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * One column of a lake table: what it is, without what is in it. Stored as JSON with each dataset version.
 *
 * @param type the DuckDB type name, e.g. {@code VARCHAR}, {@code BIGINT}, {@code DECIMAL(5,2)}, {@code STRUCT(a INTEGER)}
 */
public record LakeColumn(int position, String name, String type) {

	/** Text: blanks and spelling variants only exist here. */
	@JsonIgnore
	public boolean isText() {
		return type.equals("VARCHAR");
	}

	/** STRUCT, MAP, LIST/ARRAY: no shapes or candidate values. */
	@JsonIgnore
	public boolean isNested() {
		return type.startsWith("STRUCT(") || type.startsWith("MAP(") || type.startsWith("UNION(") || type.endsWith("]");
	}

	/** The quoted column name. */
	public String sql() {
		return identifier(name);
	}

	/**
	 * The column as comparable text: trimmed for VARCHAR, the string form for other types (a DECIMAL -1 is
	 * {@code -1.0}). This is what shapes, candidates and the null replacement all match on.
	 */
	public String textSql() {
		return isText() ? "trim(" + sql() + ")" : "CAST(" + sql() + " AS VARCHAR)";
	}

}
