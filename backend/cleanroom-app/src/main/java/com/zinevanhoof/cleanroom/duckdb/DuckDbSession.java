package com.zinevanhoof.cleanroom.duckdb;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Comparator;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * One job's DuckDB: an on-disk database in its own temp directory (spills there too), with httpfs set up for
 * Garage and the DuckLake attached as {@value #LAKE}. Closing it deletes the directory.
 */
public final class DuckDbSession implements AutoCloseable {

	public static final String LAKE = com.zinevanhoof.cleanroom.lake.LakeConnections.LAKE;

	private final Path directory;

	private final Connection connection;

	/** The configured {@code threads}, restored after {@link #singleThreaded}. */
	private final int threads;

	DuckDbSession(Path directory, Connection connection, int threads) {
		this.directory = directory;
		this.connection = connection;
		this.threads = threads;
	}

	/** Work on the session that may throw {@link SQLException}. */
	@FunctionalInterface
	public interface Work<T> {

		T run() throws SQLException;

	}

	public Connection connection() {
		return connection;
	}

	/** The session's temp directory, for files that should go when it closes. */
	public Path directory() {
		return directory;
	}

	public void execute(String sql) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	/**
	 * Runs lake writes whose row order gives the rows their rowids (loading a table, rewriting one) on one thread, then
	 * sets {@code threads} back. DuckLake numbers a written file's rows by their position in it, and with several threads
	 * its parquet writer does not always keep the order of what it is given: on DuckDB 1.5.6 a rewrite of 300,000 rows
	 * swapped two 122,880-row groups in about 1 of 25 runs, and 5 million rows in 2 of 4 (2.0.1 still does it, more
	 * rarely). Call it outside a transaction: the writes may run their own, and setting threads back must not run in an
	 * aborted one.
	 */
	public <T> T singleThreaded(Work<T> work) throws SQLException {
		execute("SET threads = 1");
		T result;
		try {
			result = work.run();
		}
		catch (SQLException | RuntimeException e) {
			try {
				execute("SET threads = " + threads);
			}
			catch (SQLException restore) {
				e.addSuppressed(restore);
			}
			throw e;
		}
		execute("SET threads = " + threads);
		return result;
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

	/**
	 * Results stream ({@code jdbc_stream_results}): without it the driver materializes a whole result in native memory
	 * before the first row, e.g. every distinct value of a column. A streaming result is invalidated by the next query
	 * on the connection, so read each result to the end (or close it) before running another.
	 */
	static DuckDbSession open(Path directory, int threads) throws SQLException {
		Properties properties = new Properties();
		properties.setProperty("jdbc_stream_results", "true");
		return new DuckDbSession(directory,
				DriverManager.getConnection("jdbc:duckdb:" + directory.resolve("job.duckdb"), properties), threads);
	}

}
