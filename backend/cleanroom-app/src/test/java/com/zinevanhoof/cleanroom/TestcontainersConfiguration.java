package com.zinevanhoof.cleanroom;

import com.zinevanhoof.cleanroom.duckdb.DuckDbSessions;
import com.zinevanhoof.cleanroom.version.DatasetVersionRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.Network;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * Real infrastructure for the tests: Postgres (which also hosts Kratos' own database, as in infra/compose.yaml), Ory
 * Kratos itself, and Garage with the uploads and lake buckets.
 * <p>
 * No LLM and no placeholder detector: both point at a closed port, so the real fallbacks run (scan results without
 * verdicts, text columns with SQL candidates only), and tests never reach services running on this machine. Tests that
 * want the detector start it themselves (ScanWithDetectorTests); the one test that wants an LLM uses the server
 * named by {@link TestLlm#VARIABLE} and is skipped without it (ScanWithLlmTests).
 * <p>
 * The worker is off in tests (src/test/resources/config/application.properties), so queued jobs stay QUEUED; the
 * pipeline tests turn it on.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	@Bean
	Network network() {
		return Network.newNetwork();
	}

	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer(Network network) {
		return new PostgreSQLContainer(DockerImageName.parse("postgres:latest"))
			.withNetwork(network)
			.withNetworkAliases(KratosContainer.POSTGRES_ALIAS)
			.withCopyFileToContainer(MountableFile.forHostPath("../../infra/postgres/init-kratos.sql"),
					"/docker-entrypoint-initdb.d/init-kratos.sql");
	}

	@Bean
	KratosContainer kratosContainer(Network network, PostgreSQLContainer postgres) {
		// Kratos migrates its schema into Postgres before it can serve.
		postgres.start();
		KratosContainer.migrate(network);
		return new KratosContainer(network);
	}

	@Bean
	DynamicPropertyRegistrar kratosProperties(KratosContainer kratos) {
		return registry -> registry.add("cleanroom.kratos.public-url", kratos::publicUrl);
	}

	@Bean
	GarageContainer garageContainer() {
		GarageContainer garage = new GarageContainer("uploads");
		garage.start();
		garage.createBucket("lake");
		return garage;
	}

	/** The lake settings ({@code cleanroom.lake.*}) default to these too. */
	@Bean
	DynamicPropertyRegistrar garageProperties(GarageContainer garage) {
		return registry -> {
			registry.add("spring.cloud.aws.s3.endpoint", garage::s3Endpoint);
			registry.add("spring.cloud.aws.credentials.access-key", () -> GarageContainer.ACCESS_KEY);
			registry.add("spring.cloud.aws.credentials.secret-key", () -> GarageContainer.SECRET_KEY);
		};
	}

	/** The LLM of a test that imports one (a {@link TestLlm} bean), otherwise a closed port. */
	@Bean
	DynamicPropertyRegistrar llmUrl(ObjectProvider<TestLlm> llm) {
		return registry -> {
			registry.add("spring.ai.openai.base-url", () -> {
				TestLlm test = llm.getIfAvailable();
				return test == null ? "http://127.0.0.1:1/v1" : test.baseUrl();
			});
			registry.add("spring.ai.openai.chat.max-retries", () -> 0);
		};
	}

	/** The detector of a test that imports one (a {@link DetectorContainer} bean), otherwise a closed port. */
	@Bean
	DynamicPropertyRegistrar detectorUrl(ObjectProvider<DetectorContainer> detector) {
		return registry -> registry.add("cleanroom.worker.detector.url", () -> {
			DetectorContainer container = detector.getIfAvailable();
			return container == null ? "http://127.0.0.1:1" : container.url();
		});
	}

	@Bean
	KratosTestSupport kratosTestSupport(KratosContainer kratos) {
		return new KratosTestSupport(kratos);
	}

	@Bean(destroyMethod = "close")
	WorkerTestSupport workerTestSupport(JdbcClient db, DatasetVersionRepository versions, DuckDbSessions sessions,
			GarageContainer garage) {
		return new WorkerTestSupport(db, versions, sessions, garage);
	}

}
