package com.zinevanhoof.cleanroom;

import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * The placeholder detector service, from the image that any compose start (or {@code docker compose -f
 * infra/compose.yaml build detector}) builds. That image holds gitignored training output (detector/models), so it is never pulled:
 * tests that need it are skipped when it has not been built on this machine ({@link #imageBuilt()}).
 */
public class DetectorContainer extends GenericContainer<DetectorContainer> {

	public static final String IMAGE = "cleanroom-detector:latest";

	private static final int PORT = 8095;

	public DetectorContainer() {
		super(DockerImageName.parse(IMAGE));
		withExposedPorts(PORT);
		waitingFor(Wait.forHttp("/health"));
	}

	/** For {@code @EnabledIf}: whether the image exists locally. */
	public static boolean imageBuilt() {
		return !DockerClientFactory.instance().client().listImagesCmd().withReferenceFilter(IMAGE).exec().isEmpty();
	}

	/** The base URL for {@code cleanroom.worker.detector.url}. */
	public String url() {
		return "http://" + getHost() + ":" + getMappedPort(PORT);
	}

}
