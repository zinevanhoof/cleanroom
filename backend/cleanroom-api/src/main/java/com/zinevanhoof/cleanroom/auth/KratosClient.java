package com.zinevanhoof.cleanroom.auth;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Resolves a browser's Kratos session cookie to an identity via {@code GET /sessions/whoami}. */
@Slf4j
@Component
public class KratosClient {

	private final RestClient restClient;

	KratosClient(RestClient.Builder builder, KratosProperties properties) {
		this.restClient = builder.baseUrl(properties.publicUrl()).build();
	}

	/**
	 * @param cookieHeader the request's {@code Cookie} header, forwarded as is
	 * @return the identity, or empty when Kratos does not accept the session (or cannot be reached)
	 */
	public Optional<KratosIdentity> whoami(String cookieHeader) {
		try {
			return restClient.get()
				.uri("/sessions/whoami")
				.header(HttpHeaders.COOKIE, cookieHeader)
				.exchange((request, response) -> {
					if (response.getStatusCode().is2xxSuccessful())
						return Optional.ofNullable(response.bodyTo(Session.class)).map(Session::toIdentity);
					if (response.getStatusCode() != HttpStatus.UNAUTHORIZED && response.getStatusCode() != HttpStatus.FORBIDDEN)
						log.warn("Kratos whoami returned {}", response.getStatusCode());
					return Optional.empty();
				});
		}
		catch (RestClientException e) {
			log.warn("Kratos whoami failed: {}", e.getMessage());
			return Optional.empty();
		}
	}

	record Session(Identity identity) {

		KratosIdentity toIdentity() {
			String email = identity.traits() == null ? null : (String) identity.traits().get("email");
			boolean verified = identity.verifiableAddresses() != null && identity.verifiableAddresses().stream()
				.anyMatch(address -> address.verified() && address.value() != null && address.value().equalsIgnoreCase(email));
			return new KratosIdentity(identity.id(), email, verified);
		}
	}

	record Identity(UUID id, Map<String, Object> traits,
			@JsonProperty("verifiable_addresses") List<VerifiableAddress> verifiableAddresses) {
	}

	record VerifiableAddress(String value, boolean verified) {
	}

}
