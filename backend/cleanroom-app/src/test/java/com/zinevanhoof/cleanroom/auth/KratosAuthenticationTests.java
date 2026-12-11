package com.zinevanhoof.cleanroom.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.zinevanhoof.cleanroom.KratosTestSupport;
import com.zinevanhoof.cleanroom.KratosTestSupport.SignedIn;
import com.zinevanhoof.cleanroom.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The Kratos session filter and security rules against a real Kratos. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class KratosAuthenticationTests {

	@Autowired
	MockMvcTester mvc;

	@Autowired
	KratosTestSupport kratos;

	@MockitoSpyBean
	KratosClient kratosClient;

	@BeforeEach
	void resetSpy() {
		clearInvocations(kratosClient);
	}

	@Test
	void validSessionIsAuthenticatedAsTheKratosIdentity() {
		SignedIn user = kratos.signIn(true);

		assertThat(mvc.get().uri("/api/me").cookie(user.cookie()))
			.hasStatusOk()
			.bodyJson()
			.hasPathSatisfying("$.id", id -> id.assertThat().isEqualTo(user.identityId().toString()))
			.hasPathSatisfying("$.email", email -> email.assertThat().isEqualTo(user.email()))
			.hasPathSatisfying("$.emailVerified", verified -> verified.assertThat().isEqualTo(true))
			.hasPathSatisfying("$.limits.maxFileBytes", max -> max.assertThat().isEqualTo(1073741824));
	}

	@Test
	void unverifiedEmailIsReported() {
		SignedIn user = kratos.signIn(false);

		assertThat(mvc.get().uri("/api/me").cookie(user.cookie()))
			.hasStatusOk()
			.bodyJson()
			.hasPathSatisfying("$.emailVerified", verified -> verified.assertThat().isEqualTo(false));
	}

	@Test
	void invalidSessionIsUnauthorizedJson() {
		assertThat(mvc.get().uri("/api/me").cookie(new Cookie(KratosTestSupport.SESSION_COOKIE, "not-a-session")))
			.hasStatus(HttpStatus.UNAUTHORIZED)
			.bodyJson()
			.hasPathSatisfying("$.error", error -> error.assertThat().isEqualTo("unauthorized"));
		verify(kratosClient, times(1)).whoami(any());
	}

	@Test
	void requestWithoutCookieDoesNotCallKratos() {
		assertThat(mvc.get().uri("/api/me")).hasStatus(HttpStatus.UNAUTHORIZED);
		verify(kratosClient, never()).whoami(any());
	}

	@Test
	void sessionLookupIsCached() {
		SignedIn user = kratos.signIn(true);

		assertThat(mvc.get().uri("/api/me").cookie(user.cookie())).hasStatusOk();
		assertThat(mvc.get().uri("/api/me").cookie(user.cookie())).hasStatusOk();

		verify(kratosClient, times(1)).whoami(any());
	}

	@Test
	void healthIsPublic() {
		assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
	}

	@Test
	void pathsOutsideTheApiAreDenied() {
		SignedIn user = kratos.signIn(true);

		assertThat(mvc.get().uri("/actuator/env").cookie(user.cookie())).hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void csrfTokenIsStableAcrossAuthenticatedRequests() {
		SignedIn user = kratos.signIn(true);
		Cookie xsrf = mvc.get().uri("/api/me").cookie(user.cookie()).exchange().getResponse().getCookie("XSRF-TOKEN");
		assertThat(xsrf).isNotNull();

		// A browser sends the cookie back; the server must not replace it, or the next POST's header would be stale.
		assertThat(mvc.get().uri("/api/me").cookie(user.cookie(), xsrf).exchange().getResponse().getCookie("XSRF-TOKEN"))
			.isNull();
	}

	@Test
	void stateChangingRequestWithoutCsrfTokenIsRejected() {
		SignedIn user = kratos.signIn(true);

		assertThat(mvc.post().uri("/api/me").cookie(user.cookie())).hasStatus(HttpStatus.FORBIDDEN);
	}

}
