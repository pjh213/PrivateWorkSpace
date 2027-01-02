package com.pjh213.privateworkspace.auth;

import java.io.IOException;

import com.pjh213.privateworkspace.member.MemberService;
import com.pjh213.privateworkspace.member.Permission;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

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
	private final MemberService members;

	SecurityConfig(ObjectMapper mapper, MemberService members) {
		this.members = members;
		this.mapper = mapper;
	}

	@Bean
	SecurityFilterChain security(HttpSecurity http, GoogleOwnerService ownerService,
			@Value("${GOOGLE_CLIENT_ID:}") String clientId,
			@Value("${GOOGLE_CLIENT_SECRET:}") String secret,
			@Value("${GOOGLE_REDIRECT_URI:http://localhost:8080/login/oauth2/code/google}") String redirectUri)
			throws Exception {
		http.authorizeHttpRequests(auth -> auth
						.requestMatchers(HttpMethod.GET, "/api/auth/me", "/api/auth/csrf", "/api/auth/permissions")
							.access(allowed(null))
						.requestMatchers("/api/calendar/**").access(allowed(Permission.CALENDAR))
						.requestMatchers(HttpMethod.GET, "/api/devices", "/api/devices/*/status")
							.access(allowed(Permission.DEVICE_STATUS))
						.requestMatchers(HttpMethod.POST, "/api/devices/*/wake")
							.access(allowed(Permission.DEVICE_WAKE))
						.requestMatchers(HttpMethod.GET, "/api/files/list", "/api/files/download",
							"/api/files/preview", "/api/files/recent")
							.access(allowed(Permission.FILE_READ))
						.requestMatchers(HttpMethod.PUT, "/api/files/upload")
							.access(allowed(Permission.FILE_UPLOAD))
						.requestMatchers(HttpMethod.POST, "/api/files/folder")
							.access(fileChanges(false))
						.requestMatchers(HttpMethod.POST, "/api/files/move")
							.access(fileChanges(true))
						.requestMatchers(HttpMethod.POST, "/api/files/delete")
							.access(allowed(Permission.FILE_DELETE))
						.requestMatchers(HttpMethod.POST, "/api/files/share")
							.access(allowed(Permission.FILE_SHARE))
						.requestMatchers("/api/files/account", "/api/files/setup", "/api/files/connect",
								"/api/files/confirm", "/api/files/disconnect")
							.access(fileAccess())
						.anyRequest().hasRole("OWNER"))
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
						} else if (ex instanceof GoogleOwnerService.Pending pending) {
							res.setStatus(403);
							res.setContentType(MediaType.APPLICATION_JSON_VALUE);
							mapper.writeValue(res.getOutputStream(),
									new ApiResponse<>(false, pending.id, "APPROVAL_PENDING"));
						} else {
							error(res, HttpStatus.FORBIDDEN);
						}
					}));
		}
		return http.build();
	}

	private AuthorizationManager<RequestAuthorizationContext> fileChanges(boolean move) {
		return (supplier, context) -> {
			var user = supplier.get();
			if (user.getAuthorities().stream().anyMatch(a -> "ROLE_OWNER".equals(a.getAuthority())))
				return new AuthorizationDecision(true);
			if (user.getAuthorities().stream().noneMatch(a -> "ROLE_MEMBER".equals(a.getAuthority()))
					|| !members.allows(user.getName(), null)) return new AuthorizationDecision(false);
			var grants = members.permissions(user.getName());
			return new AuthorizationDecision(grants.contains(Permission.FILE_READ)
					&& grants.contains(Permission.FILE_UPLOAD) && (!move || grants.contains(Permission.FILE_DELETE)));
		};
	}

	private AuthorizationManager<RequestAuthorizationContext> fileAccess() {
		return (supplier, context) -> {
			var user = supplier.get();
			boolean owner = user.getAuthorities().stream().anyMatch(a -> "ROLE_OWNER".equals(a.getAuthority()));
			boolean member = user.getAuthorities().stream().anyMatch(a -> "ROLE_MEMBER".equals(a.getAuthority()));
			return new AuthorizationDecision(owner || (member && members.allows(user.getName(), null)
					&& members.permissions(user.getName()).stream().anyMatch(p -> p.name().startsWith("FILE_"))));
		};
	}

	private AuthorizationManager<RequestAuthorizationContext> allowed(Permission permission) {
		return (supplier, context) -> {
			var user = supplier.get();
			boolean owner = user.getAuthorities().stream().anyMatch(a -> "ROLE_OWNER".equals(a.getAuthority()));
			boolean member = user.getAuthorities().stream().anyMatch(a -> "ROLE_MEMBER".equals(a.getAuthority()));
			return new AuthorizationDecision(owner || (member && members.allows(user.getName(), permission)));
		};
	}

	private void error(HttpServletResponse response, HttpStatus status) throws IOException {
		response.setStatus(status.value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		mapper.writeValue(response.getOutputStream(), ApiResponse.failure(status.name()));
	}
}
