package com.zinevanhoof.cleanroom.worker;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/** Single-node Garage with the same image, config and default key as infra/compose.yaml. */
public class GarageContainer extends GenericContainer<GarageContainer> {

	public static final String ACCESS_KEY = "GKc3b23699bf4e90d9c136fca4af95af73";

	public static final String SECRET_KEY = "1ad0f60ab53c97527508189bcb348c2b4d8a69177f4e421bb1cbe9d7fdf6e9e2";

	private static final String ADMIN_TOKEN = "test-admin-token";

	private static final int S3_PORT = 3900;

	private static final int ADMIN_PORT = 3903;

	/** @param defaultBucket created at startup and readable/writable with the default key */
	public GarageContainer(String defaultBucket) {
		super(DockerImageName.parse("dxflrs/garage:v2.4.1"));
		withCommand("/garage", "server", "--single-node", "--default-bucket");
		withEnv("GARAGE_RPC_SECRET", "0".repeat(64));
		withEnv("GARAGE_ADMIN_TOKEN", ADMIN_TOKEN);
		withEnv("GARAGE_DEFAULT_ACCESS_KEY", ACCESS_KEY);
		withEnv("GARAGE_DEFAULT_SECRET_KEY", SECRET_KEY);
		withEnv("GARAGE_DEFAULT_BUCKET", defaultBucket);
		withCopyFileToContainer(MountableFile.forHostPath("../../infra/garage/garage.toml"), "/etc/garage.toml");
		withExposedPorts(S3_PORT, ADMIN_PORT);
		waitingFor(Wait.forHttp("/v2/GetBucketInfo?globalAlias=" + defaultBucket)
			.forPort(ADMIN_PORT)
			.withHeader("Authorization", "Bearer " + ADMIN_TOKEN)
			.forStatusCode(200));
	}

	public String s3Endpoint() {
		return "http://" + getHost() + ":" + getMappedPort(S3_PORT);
	}

	/** Creates another bucket and gives the default key read, write and owner rights on it. */
	public void createBucket(String name) {
		String created = admin("POST", "/v2/CreateBucket", "{\"globalAlias\":\"" + name + "\"}");
		String bucketId = created.replaceAll("(?s).*?\"id\"\\s*:\\s*\"([0-9a-f]+)\".*", "$1");
		admin("POST", "/v2/AllowBucketKey", """
				{"bucketId":"%s","accessKeyId":"%s","permissions":{"read":true,"write":true,"owner":true}}"""
			.formatted(bucketId, ACCESS_KEY));
	}

	private String admin(String method, String path, String body) {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + getHost() + ":" + getMappedPort(ADMIN_PORT) + path))
			.header("Authorization", "Bearer " + ADMIN_TOKEN)
			.header("Content-Type", "application/json")
			.method(method, HttpRequest.BodyPublishers.ofString(body))
			.build();
		try {
			HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() != 200)
				throw new IllegalStateException(path + " -> " + response.statusCode() + ": " + response.body());
			return response.body();
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		}
	}

}
