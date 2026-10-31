package com.zinevanhoof.cleanroom;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.Cookie;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Test fixture that produces real Kratos sessions: it creates an identity through the admin API and
 * signs it in through the browser login flow, exactly as the frontend does.
 */
public class KratosTestSupport {

	public static final String SESSION_COOKIE = "ory_kratos_session";

	private static final String PASSWORD = "correct-horse-battery-staple-42";

	private final KratosContainer kratos;

	private final HttpClient http = HttpClient.newHttpClient();

	private final JsonMapper json = JsonMapper.builder().build();

	KratosTestSupport(KratosContainer kratos) {
		this.kratos = kratos;
	}

	public record SignedIn(UUID identityId, String email, String sessionToken) {

		public Cookie cookie() {
			return new Cookie(SESSION_COOKIE, sessionToken);
		}
	}

	/** Creates a new identity with a unique email (verified when asked) and signs it in. */
	public SignedIn signIn(boolean verified) {
		String email = "user-" + UUID.randomUUID() + "@example.com";
		UUID id = createIdentity(email, verified);
		return new SignedIn(id, email, login(email));
	}

	private UUID createIdentity(String email, boolean verified) {
		Map<String, Object> body = new HashMap<>();
		body.put("schema_id", "default");
		body.put("traits", Map.of("email", email, "name", Map.of("first", "Test", "last", "User")));
		body.put("credentials", Map.of("password", Map.of("config", Map.of("password", PASSWORD))));
		if (verified)
			body.put("verifiable_addresses",
					List.of(Map.of("value", email, "verified", true, "via", "email", "status", "completed")));
		JsonNode identity = send(post(kratos.adminUrl() + "/admin/identities", body, Map.of()), 201).json();
		return UUID.fromString(identity.get("id").asString());
	}

	private String login(String email) {
		Response flowResponse = send(HttpRequest.newBuilder(URI.create(kratos.publicUrl() + "/self-service/login/browser"))
			.header("Accept", "application/json").GET().build(), 200);
		JsonNode flow = flowResponse.json();
		Map<String, Object> body = Map.of("method", "password", "identifier", email, "password", PASSWORD,
				"csrf_token", csrfToken(flow));
		Response login = send(post(kratos.publicUrl() + "/self-service/login?flow=" + flow.get("id").asString(), body,
				flowResponse.cookies()), 200);
		String session = login.cookies().get(SESSION_COOKIE);
		if (session == null)
			throw new IllegalStateException("Kratos login set no session cookie");
		return session;
	}

	private static String csrfToken(JsonNode flow) {
		for (JsonNode node : flow.get("ui").get("nodes")) {
			JsonNode attributes = node.get("attributes");
			if ("csrf_token".equals(attributes.path("name").asString()))
				return attributes.get("value").asString();
		}
		throw new IllegalStateException("Login flow has no csrf_token");
	}

	private HttpRequest post(String url, Object body, Map<String, String> cookies) {
		var builder = HttpRequest.newBuilder(URI.create(url))
			.header("Accept", "application/json")
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
		if (!cookies.isEmpty())
			builder.header("Cookie", String.join("; ", cookies.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList()));
		return builder.build();
	}

	private record Response(String body, Map<String, String> cookies, JsonMapper mapper) {

		JsonNode json() {
			return mapper.readTree(body);
		}
	}

	private Response send(HttpRequest request, int expectedStatus) {
		try {
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() != expectedStatus)
				throw new IllegalStateException("%s %s -> %d: %s".formatted(request.method(), request.uri(),
						response.statusCode(), response.body()));
			// Cookies are tracked by hand: java.net.CookieManager rejects cookies scoped to a dotless domain like "localhost".
			Map<String, String> cookies = new HashMap<>();
			for (String header : response.headers().allValues("Set-Cookie")) {
				String pair = header.split(";", 2)[0];
				int eq = pair.indexOf('=');
				cookies.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
			}
			return new Response(response.body(), cookies, json);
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
