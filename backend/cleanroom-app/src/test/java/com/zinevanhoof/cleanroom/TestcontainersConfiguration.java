package com.zinevanhoof.cleanroom;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import com.zinevanhoof.cleanroom.duckdb.DuckDbSessions;
import com.zinevanhoof.cleanroom.version.ColumnShapeRepository;
import com.zinevanhoof.cleanroom.version.DatasetVersionRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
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
 * The containers are started once per test JVM ({@link Shared}) and used by every Spring context, since starting them
 * took most of a context's startup. Each context still gets a database of its own ({@link #postgresConnection}), so
 * contexts do not see each other's rows: a context with the worker on never runs the jobs an API test leaves QUEUED,
 * and each has its own lake catalog. Buckets and Kratos are shared; object keys, lake tables and identities all carry
 * random ids. The containers are not beans: Spring Boot stops container beans when their context closes.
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

	/**
	 * Started on first use: Postgres then Kratos (it migrates into Postgres first), and Garage alongside. Starting is not
	 * done in a static initializer: Garage's thread would wait for that initializer to finish, a deadlock.
	 */
	@SuppressWarnings("resource")
	static final class Shared {

		private static final Network NETWORK = Network.newNetwork();

		private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:latest"))
			.withNetwork(NETWORK)
			.withNetworkAliases(KratosContainer.POSTGRES_ALIAS)
			.withCopyFileToContainer(MountableFile.forHostPath("../../infra/postgres/init-kratos.sql"),
					"/docker-entrypoint-initdb.d/init-kratos.sql");

		private static final KratosContainer KRATOS = new KratosContainer(NETWORK);

		private static final GarageContainer GARAGE = new GarageContainer("uploads");

		private static final AtomicInteger DATABASES = new AtomicInteger();

		private static boolean started;

		private static synchronized void start() {
			if (started)
				return;
			CompletableFuture<Void> garage = CompletableFuture.runAsync(() -> {
				GARAGE.start();
				GARAGE.createBucket("lake");
			});
			POSTGRES.start();
			KratosContainer.migrate(NETWORK);
			KRATOS.start();
			garage.join();
			started = true;
		}

		static KratosContainer kratos() {
			start();
			return KRATOS;
		}

		static GarageContainer garage() {
			start();
			return GARAGE;
		}

		static PostgreSQLContainer postgres() {
			start();
			return POSTGRES;
		}

		/** A new, empty database in the shared Postgres. */
		static String newDatabase() {
			PostgreSQLContainer postgres = postgres();
			String name = "cleanroom_" + DATABASES.incrementAndGet();
			try (Connection connection = postgres.createConnection(""); Statement statement = connection.createStatement()) {
				statement.execute("CREATE DATABASE " + name);
			}
			catch (SQLException e) {
				throw new IllegalStateException("Could not create test database " + name, e);
			}
			return postgres.getJdbcUrl().replaceFirst("/" + postgres.getDatabaseName() + "(?=\\?|$)", "/" + name);
		}

		private Shared() {
		}

	}

	/** This context's own database in the shared Postgres; the app, Flyway and the lake catalog all use it. */
	@Bean
	JdbcConnectionDetails postgresConnection() {
		String url = Shared.newDatabase();
		return new JdbcConnectionDetails() {

			@Override
			public String getJdbcUrl() {
				return url;
			}

			@Override
			public String getUsername() {
				return Shared.postgres().getUsername();
			}

			@Override
			public String getPassword() {
				return Shared.postgres().getPassword();
			}

		};
	}

	@Bean
	DynamicPropertyRegistrar kratosProperties() {
		return registry -> registry.add("cleanroom.kratos.public-url", Shared.kratos()::publicUrl);
	}

	/** The lake settings ({@code cleanroom.lake.*}) default to these too. */
	@Bean
	DynamicPropertyRegistrar garageProperties() {
		return registry -> {
			registry.add("spring.cloud.aws.s3.endpoint", Shared.garage()::s3Endpoint);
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
	KratosTestSupport kratosTestSupport() {
		return new KratosTestSupport(Shared.kratos());
	}

	@Bean
	TestLake testLake(JdbcConnectionDetails postgres) {
		return new TestLake(Shared.garage(), postgres);
	}

	@Bean(destroyMethod = "close")
	WorkerTestSupport workerTestSupport(JdbcClient db, DatasetVersionRepository versions, ColumnShapeRepository shapes,
			DuckDbSessions sessions) {
		return new WorkerTestSupport(db, versions, shapes, sessions, Shared.garage());
	}

}
