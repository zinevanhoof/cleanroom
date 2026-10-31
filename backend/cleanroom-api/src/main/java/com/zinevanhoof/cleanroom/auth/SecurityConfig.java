package com.zinevanhoof.cleanroom.auth;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy;

/**
 * Kratos owns the session; the API is stateless and only checks the Kratos cookie on each request.
 * CSRF uses the SPA setup: an {@code XSRF-TOKEN} cookie the frontend echoes back as {@code X-XSRF-TOKEN}.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, KratosClient kratos, KratosProperties properties) {
		return http
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			// Sign-in happens at Kratos, so there is no login here to rotate the token on. Stateless session management
			// would otherwise treat every authenticated request as a login and replace the XSRF-TOKEN cookie each time.
			.csrf(csrf -> csrf.spa().sessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy()))
			.formLogin(AbstractHttpConfigurer::disable)
			.httpBasic(AbstractHttpConfigurer::disable)
			.logout(AbstractHttpConfigurer::disable)
			.addFilterBefore(new KratosSessionFilter(kratos, properties), AnonymousAuthenticationFilter.class)
			.authorizeHttpRequests(requests -> requests
				// SSE responses complete on an async dispatch, which has no security context of its own.
				.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
				.requestMatchers("/actuator/health").permitAll()
				.requestMatchers("/api/**").authenticated()
				.anyRequest().denyAll())
			.exceptionHandling(exceptions -> exceptions.authenticationEntryPoint((request, response, e) -> {
				response.setStatus(HttpStatus.UNAUTHORIZED.value());
				response.setContentType(MediaType.APPLICATION_JSON_VALUE);
				response.getWriter().write("{\"error\":\"unauthorized\"}");
			}))
			.build();
	}

}
