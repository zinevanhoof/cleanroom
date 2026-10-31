package com.zinevanhoof.cleanroom.worker;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/** Real infrastructure for worker tests: Postgres, RabbitMQ and Garage with the uploads and lake buckets. */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer() {
		return new PostgreSQLContainer(DockerImageName.parse("postgres:latest"));
	}

	@Bean
	@ServiceConnection
	RabbitMQContainer rabbitContainer() {
		return new RabbitMQContainer(DockerImageName.parse("rabbitmq:latest"));
	}

	@Bean
	GarageContainer garageContainer() {
		GarageContainer garage = new GarageContainer("uploads");
		garage.start();
		garage.createBucket("lake");
		return garage;
	}

	@Bean
	DynamicPropertyRegistrar garageProperties(GarageContainer garage) {
		return registry -> {
			registry.add("cleanroom.storage.endpoint", garage::s3Endpoint);
			registry.add("cleanroom.storage.access-key", () -> GarageContainer.ACCESS_KEY);
			registry.add("cleanroom.storage.secret-key", () -> GarageContainer.SECRET_KEY);
		};
	}

}
