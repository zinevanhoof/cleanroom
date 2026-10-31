package com.zinevanhoof.cleanroom.worker.duckdb;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * One job's DuckDB: an on-disk database in its own temp directory (spills there too), with httpfs set up for
 * Garage and the DuckLake attached as {@value #LAKE}. Closing it deletes the directory.
 */
public final class DuckDbSession implements AutoCloseable {

	public static final String LAKE = "lake";

	private final Path directory;

	private final Connection connection;

	DuckDbSession(Path directory, Connection connection) {
		this.directory = directory;
		this.connection = connection;
	}

	public Connection connection() {
		return connection;
	}

	public void execute(String sql) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	@Override
	public void close() {
		try {
			connection.close();
		}
		catch (SQLException e) {
			// The directory is deleted below either way.
		}
		finally {
			delete(directory);
		}
	}

	static void delete(Path directory) {
		try (Stream<Path> paths = Files.walk(directory)) {
			paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	static DuckDbSession open(Path directory) throws SQLException {
		return new DuckDbSession(directory, DriverManager.getConnection("jdbc:duckdb:" + directory.resolve("job.duckdb")));
	}

}
