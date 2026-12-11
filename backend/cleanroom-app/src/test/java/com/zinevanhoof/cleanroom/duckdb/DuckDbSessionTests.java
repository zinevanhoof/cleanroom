package com.zinevanhoof.cleanroom.duckdb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import com.zinevanhoof.cleanroom.config.WorkerProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** {@link DuckDbSession#singleThreaded} on a real job session. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class DuckDbSessionTests {

	@Autowired
	DuckDbSessions sessions;

	@Autowired
	WorkerProperties properties;

	@Test
	void singleThreadedRunsOnOneThreadAndThenSetsThreadsBack() throws Exception {
		int configured = properties.duckdb().threads();
		assertThat(configured).isGreaterThan(1);
		try (DuckDbSession session = sessions.open()) {
			assertThat(threads(session)).isEqualTo(configured);

			assertThat(session.singleThreaded(() -> threads(session))).isEqualTo(1);
			assertThat(threads(session)).isEqualTo(configured);

			assertThatThrownBy(() -> session.singleThreaded(() -> {
				session.execute("SELECT * FROM no_such_table");
				return null;
			})).isInstanceOf(SQLException.class);
			assertThat(threads(session)).isEqualTo(configured);
		}
	}

	private static long threads(DuckDbSession session) throws SQLException {
		try (Statement statement = session.connection().createStatement();
				ResultSet result = statement.executeQuery("SELECT current_setting('threads')")) {
			result.next();
			return result.getLong(1);
		}
	}

}
