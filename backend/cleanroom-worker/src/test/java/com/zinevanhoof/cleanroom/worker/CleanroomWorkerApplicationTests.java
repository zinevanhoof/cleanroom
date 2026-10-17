package com.zinevanhoof.cleanroom.worker;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Starts the worker against Postgres + RabbitMQ containers. Flyway (test-only) applies the
 * cleanroom-db migrations and Hibernate validates the schema (ddl-auto=validate).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "spring.ai.openai.api-key=test-dummy-key")
class CleanroomWorkerApplicationTests {

	@Test
	void contextLoads() {
	}

}
