package com.zinevanhoof.cleanroom.duckdb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** {@link LakeTable#snapshot} on a real lake. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class LakeTableTests {

	@Autowired
	DuckDbSessions sessions;

	@Test
	void snapshotFollowsRewritesAndRejectsGaps() throws Exception {
		LakeTable table = LakeTable.of(UUID.randomUUID());
		try (DuckDbSession session = sessions.open()) {
			session.execute("CREATE TABLE " + table.sql() + " AS SELECT range AS id FROM range(10)");
			long created = LakeTable.currentSnapshot(session);
			assertThat(table.snapshot(session, created)).isEqualTo(new LakeSnapshot(created, 0, 10));

			session.execute("BEGIN; DELETE FROM %1$s; INSERT INTO %1$s SELECT range FROM range(10); COMMIT".formatted(table.sql()));
			long rewritten = LakeTable.currentSnapshot(session);
			assertThat(table.snapshot(session, rewritten)).isEqualTo(new LakeSnapshot(rewritten, 10, 10));

			session.execute("DELETE FROM " + table.sql() + " WHERE id = 4");
			long gap = LakeTable.currentSnapshot(session);
			assertThatThrownBy(() -> table.snapshot(session, gap)).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("gaps");

			session.execute("DELETE FROM " + table.sql());
			long empty = LakeTable.currentSnapshot(session);
			assertThat(table.snapshot(session, empty)).isEqualTo(new LakeSnapshot(empty, 0, 0));
		}
	}

}
