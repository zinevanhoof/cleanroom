package com.zinevanhoof.cleanroom;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.Network;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * Real infrastructure for API tests: Postgres (which also hosts Kratos' own database, as in
 * infra/compose.yaml), RabbitMQ, Garage and Ory Kratos itself.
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
	@ServiceConnection
	RabbitMQContainer rabbitContainer() {
		return new RabbitMQContainer(DockerImageName.parse("rabbitmq:latest"));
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
		return new GarageContainer("uploads");
	}

	@Bean
	DynamicPropertyRegistrar garageProperties(GarageContainer garage) {
		return registry -> {
			registry.add("spring.cloud.aws.s3.endpoint", garage::s3Endpoint);
			registry.add("spring.cloud.aws.credentials.access-key", () -> GarageContainer.ACCESS_KEY);
			registry.add("spring.cloud.aws.credentials.secret-key", () -> GarageContainer.SECRET_KEY);
		};
	}

	@Bean
	KratosTestSupport kratosTestSupport(KratosContainer kratos) {
		return new KratosTestSupport(kratos);
	}

}
