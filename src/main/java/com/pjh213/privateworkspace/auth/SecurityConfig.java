package com.pjh213.privateworkspace.auth;

import java.io.IOException;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.ObjectMapper;

import com.pjh213.privateworkspace.global.ApiResponse;

@Configuration
class SecurityConfig {

	private final ObjectMapper mapper;

	SecurityConfig(ObjectMapper mapper) {
		this.mapper = mapper;
	}

	@Bean
	SecurityFilterChain security(HttpSecurity http, GoogleOwnerService ownerService,
			@Value("${GOOGLE_CLIENT_ID:}") String clientId,
			@Value("${GOOGLE_CLIENT_SECRET:}") String secret,
			@Value("${GOOGLE_REDIRECT_URI:http://localhost:8080/login/oauth2/code/google}") String redirectUri)
			throws Exception {
		http.authorizeHttpRequests(auth -> auth.anyRequest().hasRole("OWNER"))
				.requestCache(cache -> cache.disable())
				.exceptionHandling(errors -> errors
						.authenticationEntryPoint((req, res, ex) -> error(res, HttpStatus.UNAUTHORIZED))
						.accessDeniedHandler((req, res, ex) -> error(res, HttpStatus.FORBIDDEN)))
				.logout(logout -> logout.logoutUrl("/api/auth/logout")
						.deleteCookies("JSESSIONID")
						.logoutSuccessHandler((req, res, auth) -> res.setStatus(204)));

		if (!clientId.isBlank() && !secret.isBlank()) {
			var google = CommonOAuth2Provider.GOOGLE.getBuilder("google")
					.clientId(clientId).clientSecret(secret).scope("openid")
					.redirectUri(redirectUri).build();
			http.oauth2Login(login -> login
					.clientRegistrationRepository(new InMemoryClientRegistrationRepository(google))
					.userInfoEndpoint(info -> info.oidcUserService(ownerService))
					.defaultSuccessUrl("/api/auth/me", true)
					.failureHandler((req, res, ex) -> {
						if (ex instanceof GoogleOwnerService.OwnerNotConfigured setup) {
							res.setStatus(403);
							res.setContentType(MediaType.TEXT_PLAIN_VALUE);
							res.getWriter().write("Access denied. Your Google sub: " + setup.subject);
						} else {
							error(res, HttpStatus.FORBIDDEN);
						}
					}));
		}
		return http.build();
	}

	private void error(HttpServletResponse response, HttpStatus status) throws IOException {
		response.setStatus(status.value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		mapper.writeValue(response.getOutputStream(), ApiResponse.failure(status.name()));
	}
}
