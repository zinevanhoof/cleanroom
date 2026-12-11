package com.zinevanhoof.cleanroom.auth;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where to reach Ory Kratos' public API and how long to trust a session lookup.
 *
 * @param publicUrl         Kratos public API base URL (the API calls it directly, not via the Vite proxy)
 * @param sessionCookieName name of the cookie Kratos sets after sign-in
 * @param cacheTtl          how long a whoami result is reused for the same cookie
 * @param cacheMaxSize      maximum number of cached cookies
 */
@ConfigurationProperties("cleanroom.kratos")
public record KratosProperties(
		URI publicUrl,
		@DefaultValue("ory_kratos_session") String sessionCookieName,
		@DefaultValue("60s") Duration cacheTtl,
		@DefaultValue("10000") long cacheMaxSize) {
}
