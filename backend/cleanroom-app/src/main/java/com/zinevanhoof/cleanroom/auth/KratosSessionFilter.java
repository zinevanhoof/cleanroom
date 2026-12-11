package com.zinevanhoof.cleanroom.auth;

import java.io.IOException;
import java.util.Optional;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates requests that carry a Kratos session cookie by asking Kratos who the session belongs to.
 * Results (including rejections) are cached per cookie value, so Kratos sees at most one call per session per TTL.
 */
public class KratosSessionFilter extends OncePerRequestFilter {

	private final SecurityContextHolderStrategy contextHolder = SecurityContextHolder.getContextHolderStrategy();

	private final KratosClient kratos;

	private final String cookieName;

	private final Cache<String, Optional<KratosIdentity>> sessions;

	public KratosSessionFilter(KratosClient kratos, KratosProperties properties) {
		this.kratos = kratos;
		this.cookieName = properties.sessionCookieName();
		this.sessions = Caffeine.newBuilder()
			.expireAfterWrite(properties.cacheTtl())
			.maximumSize(properties.cacheMaxSize())
			.build();
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String session = sessionCookie(request);
		if (session != null) {
			String cookieHeader = request.getHeader(HttpHeaders.COOKIE);
			sessions.get(session, key -> kratos.whoami(cookieHeader)).ifPresent(identity -> {
				SecurityContext context = contextHolder.createEmptyContext();
				context.setAuthentication(new KratosAuthentication(identity));
				contextHolder.setContext(context);
			});
		}
		chain.doFilter(request, response);
	}

	private String sessionCookie(HttpServletRequest request) {
		if (request.getCookies() == null)
			return null;
		for (Cookie cookie : request.getCookies()) {
			if (cookieName.equals(cookie.getName()) && !cookie.getValue().isBlank())
				return cookie.getValue();
		}
		return null;
	}

}
