package com.pjh213.privateworkspace.auth;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"GOOGLE_CLIENT_ID=test-client", "GOOGLE_CLIENT_SECRET=test-secret",
		"GOOGLE_OWNER_SUB=owner-id", "GOOGLE_REDIRECT_URI=http://localhost/login/oauth2/code/google"})
class GoogleLoginTests {

	@MockitoBean OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> tokens;
	@MockitoBean JwtDecoderFactory<ClientRegistration> decoders;
	@MockitoSpyBean GoogleOwnerService owners;
	@Autowired ObjectMapper mapper;

	private MockMvc mvc;
	private MockHttpSession session;

	@BeforeEach
	void setup(@Autowired WebApplicationContext context) {
		mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
		session = new MockHttpSession();
	}

	private ResultActions login(String subject) throws Exception {
		String location = mvc.perform(get("/oauth2/authorization/google").session(session))
				.andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
		var query = UriComponentsBuilder.fromUriString(location).build().getQueryParams();
		assertEquals("openid", URLDecoder.decode(query.getFirst("scope"), StandardCharsets.UTF_8));
		assertEquals("http://localhost/login/oauth2/code/google", URLDecoder.decode(query.getFirst("redirect_uri"), StandardCharsets.UTF_8));
		when(tokens.getTokenResponse(any())).thenReturn(OAuth2AccessTokenResponse.withToken("test-access")
				.tokenType(OAuth2AccessToken.TokenType.BEARER)
				.additionalParameters(Map.of("id_token", "test-id")).build());
		when(decoders.createDecoder(any())).thenReturn(raw -> Jwt.withTokenValue(raw)
				.header("alg", "RS256").subject(subject).issuer("https://accounts.google.com")
				.audience(java.util.List.of("test-client")).claim("nonce", URLDecoder.decode(query.getFirst("nonce"), StandardCharsets.UTF_8))
				.issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build());
		return mvc.perform(get("/login/oauth2/code/google").session(session)
				.with(req -> {
					req.setRequestedSessionId(session.getId());
					req.setRequestedSessionIdValid(true);
					return req;
				})
				.param("code", "test-code").param("state", URLDecoder.decode(query.getFirst("state"), StandardCharsets.UTF_8)));
	}

	@Test
	void blocksAnonymousAccessAndForgedCallback() throws Exception {
		for (String path : new String[]{"/api/devices", "/api/devices/main/status", "/api/auth/me", "/api/auth/csrf"}) {
			mvc.perform(get(path)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
		}
		mvc.perform(get("/login/oauth2/code/google").param("code", "fake").param("state", "fake"))
				.andExpect(status().isForbidden());
	}

	@Test
	void firstLoginShowsOnlyOwnSubjectAndDoesNotGrantAccess() throws Exception {
		var unconfigured = new GoogleOwnerService("");
		doAnswer(call -> unconfigured.loadUser(call.getArgument(0))).when(owners).loadUser(any());
		login("first-id").andExpect(status().isForbidden())
				.andExpect(content().string("Access denied. Your Google sub: first-id"));
		mvc.perform(get("/api/devices").session(session)).andExpect(status().isUnauthorized());
	}

	@Test
	void deniesOtherGoogleAccounts() throws Exception {
		login("other-id").andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("FORBIDDEN"));
		mvc.perform(get("/api/devices").session(session)).andExpect(status().isUnauthorized());
	}

	@Test
	void ownerSessionRequiresCsrfAndIsInvalidatedOnLogout() throws Exception {
		String initialId = session.getId();
		login("owner-id").andExpect(redirectedUrl("/api/auth/me"));
		assertNotEquals(initialId, session.getId());
		mvc.perform(get("/api/auth/me").session(session)).andExpect(jsonPath("$.data").value("OWNER"));
		mvc.perform(get("/api/devices").session(session)).andExpect(status().isOk());
		mvc.perform(post("/api/devices/main/wake").header("X-Wake-Request", "true").session(session))
				.andExpect(status().isForbidden());
		mvc.perform(post("/api/auth/logout").session(session)).andExpect(status().isForbidden());
		var response = mvc.perform(get("/api/auth/csrf").session(session)).andExpect(status().isOk())
				.andReturn().getResponse();
		var csrf = mapper.readTree(response.getContentAsString()).get("data");
		String header = csrf.get("headerName").asString();
		String token = csrf.get("token").asString();
		mvc.perform(post("/api/devices/unknown/wake").session(session)
				.header(header, token).header("X-Wake-Request", "true")).andExpect(status().isNotFound());
		mvc.perform(post("/api/auth/logout").session(session).header(header, token))
				.andExpect(status().isNoContent()).andExpect(cookie().maxAge("JSESSIONID", 0));
		assertTrue(session.isInvalid());
	}
}
