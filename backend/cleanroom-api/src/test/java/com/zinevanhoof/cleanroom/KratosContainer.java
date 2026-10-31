package com.zinevanhoof.cleanroom;

import java.time.Duration;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/** Ory Kratos with the same image and config (infra/kratos) as local dev. */
public class KratosContainer extends GenericContainer<KratosContainer> {

	static final String POSTGRES_ALIAS = "postgres";

	private static final DockerImageName IMAGE = DockerImageName.parse("oryd/kratos:v26.2.0");

	private static final String DSN = "postgres://kratos:secret@" + POSTGRES_ALIAS + ":5432/kratos?sslmode=disable";

	private static final int PUBLIC_PORT = 4433;

	private static final int ADMIN_PORT = 4434;

	KratosContainer(Network network) {
		super(IMAGE);
		withKratosConfig(this, network);
		withCommand("serve", "-c", "/etc/config/kratos/kratos.yml", "--dev");
		withExposedPorts(PUBLIC_PORT, ADMIN_PORT);
		waitingFor(Wait.forHttp("/health/ready").forPort(ADMIN_PORT));
	}

	/** Runs {@code kratos migrate sql} to completion, like the kratos-migrate service in compose. */
	static void migrate(Network network) {
		try (GenericContainer<?> migrate = new GenericContainer<>(IMAGE)) {
			withKratosConfig(migrate, network);
			migrate.withCommand("-c", "/etc/config/kratos/kratos.yml", "migrate", "sql", "-e", "--yes")
				.withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(2)))
				.start();
		}
	}

	private static void withKratosConfig(GenericContainer<?> container, Network network) {
		container.withNetwork(network);
		container.withEnv("DSN", DSN);
		container.withCopyFileToContainer(MountableFile.forHostPath("../../infra/kratos"), "/etc/config/kratos");
	}

	public String publicUrl() {
		return "http://" + getHost() + ":" + getMappedPort(PUBLIC_PORT);
	}

	public String adminUrl() {
		return "http://" + getHost() + ":" + getMappedPort(ADMIN_PORT);
	}

}
