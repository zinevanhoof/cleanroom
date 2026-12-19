package com.zinevanhoof.cleanroom;

import java.net.URI;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import com.zinevanhoof.cleanroom.lake.LakeConnections;
import com.zinevanhoof.cleanroom.lake.LakeSettings;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;

/**
 * Writes to the test lake as the worker would, for API tests that read real lake data (the worker is off there): each
 * call attaches the lake on a fresh writable DuckDB.
 */
public class TestLake {

	private final GarageContainer garage;

	private final JdbcConnectionDetails postgres;

	public TestLake(GarageContainer garage, JdbcConnectionDetails postgres) {
		this.garage = garage;
		this.postgres = postgres;
	}

	/** The lake table of a dataset, for SQL. */
	public static String table(UUID datasetId) {
		return LakeConnections.LAKE + ".main.ds_" + datasetId.toString().replace("-", "");
	}

	/** Runs SQL on a writable lake connection and returns the new snapshot. */
	public long write(String sql) throws Exception {
		return lake(statement -> {
			statement.execute(sql);
			return single(statement, "SELECT id FROM ducklake_current_snapshot('lake')");
		});
	}

	/** The single number a query on the lake returns. */
	public long query(String sql) throws Exception {
		return lake(statement -> single(statement, sql));
	}

	private long lake(LakeWork work) throws Exception {
		LakeSettings settings = new LakeSettings(URI.create(garage.s3Endpoint()), "garage", GarageContainer.ACCESS_KEY,
				GarageContainer.SECRET_KEY, "lake", postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword(),
				"256MB", 1, null, null);
		try (Connection connection = DriverManager.getConnection("jdbc:duckdb:")) {
			LakeConnections.configure(connection, settings, false);
			try (Statement statement = connection.createStatement()) {
				return work.run(statement);
			}
		}
	}

	private static long single(Statement statement, String sql) throws Exception {
		try (ResultSet result = statement.executeQuery(sql)) {
			result.next();
			return result.getLong(1);
		}
	}

	@FunctionalInterface
	private interface LakeWork {

		long run(Statement statement) throws Exception;

	}

}
