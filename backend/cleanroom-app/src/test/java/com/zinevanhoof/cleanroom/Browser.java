package com.zinevanhoof.cleanroom;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;

import com.zinevanhoof.cleanroom.KratosTestSupport.SignedIn;
import jakarta.servlet.http.Cookie;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * A signed-in browser for API tests: sends the Kratos session cookie and, like the frontend's fetch wrapper,
 * echoes the XSRF-TOKEN cookie as X-XSRF-TOKEN on state-changing requests.
 */
public class Browser {

	public record Upload(UUID datasetId, String uploadUrl, Map<String, String> headers) {
	}

	public final SignedIn session;

	private final MockMvcTester mvc;

	private final JsonMapper json;

	private final Cookie xsrf;

	private final HttpClient http = HttpClient.newHttpClient();

	public Browser(MockMvcTester mvc, JsonMapper json, SignedIn session) {
		this.mvc = mvc;
		this.json = json;
		this.session = session;
		MvcTestResult me = get("/api/me");
		this.xsrf = me.getResponse().getCookie("XSRF-TOKEN");
		assertThat(xsrf).as("XSRF-TOKEN cookie").isNotNull();
	}

	public MvcTestResult get(String uri) {
		return mvc.get().uri(uri).cookie(session.cookie()).exchange();
	}

	public MvcTestResult post(String uri, Object body) {
		return mvc.post().uri(uri)
			.cookie(session.cookie(), xsrf)
			.header("X-XSRF-TOKEN", xsrf.getValue())
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(body))
			.exchange();
	}

	public Upload create(String name, long size) throws Exception {
		MvcTestResult result = post("/api/datasets", Map.of("name", name, "sizeBytes", size, "contentType", "text/csv"));
		assertThat(result).hasStatus(HttpStatus.CREATED);
		return json.readValue(result.getResponse().getContentAsString(), Upload.class);
	}

	/** PUTs the bytes to the presigned URL, as the browser does (straight to Garage). */
	public int put(Upload upload, byte[] body) throws IOException, InterruptedException {
		var request = HttpRequest.newBuilder(URI.create(upload.uploadUrl())).PUT(HttpRequest.BodyPublishers.ofByteArray(body));
		upload.headers().forEach(request::header);
		return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
	}

	public MvcTestResult confirm(UUID datasetId) {
		return post("/api/datasets/" + datasetId + "/confirm", Map.of());
	}

	/** Create, upload and confirm. */
	public UUID uploadAndConfirm(String name, byte[] body) throws Exception {
		Upload upload = create(name, body.length);
		assertThat(put(upload, body)).isEqualTo(200);
		assertThat(confirm(upload.datasetId())).hasStatus(HttpStatus.NO_CONTENT);
		return upload.datasetId();
	}

}
