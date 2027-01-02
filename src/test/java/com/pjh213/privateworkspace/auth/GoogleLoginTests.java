package com.pjh213.privateworkspace.auth;

import com.pjh213.privateworkspace.member.MemberService;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.MediaType;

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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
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
	@Autowired MemberService members;
	@MockitoBean com.pjh213.privateworkspace.files.Provisioning cloud;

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
		var unconfigured = new GoogleOwnerService("", members);
		doAnswer(call -> unconfigured.loadUser(call.getArgument(0))).when(owners).loadUser(any());
		login("first-id").andExpect(status().isForbidden())
				.andExpect(content().string("Access denied. Your Google sub: first-id"));
		mvc.perform(get("/api/devices").session(session)).andExpect(status().isUnauthorized());
	}

	@Test
	void queuesOtherGoogleAccounts() throws Exception {
		login("other-id").andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("APPROVAL_PENDING"));
		mvc.perform(get("/api/devices").session(session)).andExpect(status().isUnauthorized());
	}

	private ResultActions update(MockHttpSession owner, String path, String json) throws Exception {
		return mvc.perform(put(path).session(owner).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json));
	}

	@Test
	void adminCanApproveGrantRevokeAndBlockWithoutWaitingForSessionExpiry() throws Exception {
		String subject = UUID.randomUUID().toString();
		var pending = login(subject).andExpect(status().isForbidden()).andReturn().getResponse();
		String id = mapper.readTree(pending.getContentAsString()).get("data").asString();
		login(subject).andExpect(jsonPath("$.data").value(id));

		String users = "/api/admin/users";
		String statusPath = users + "/" + id + "/status";
		String permissions = users + "/" + id + "/permissions";
		String active = "{\"status\":\"ACTIVE\"}";
		String wake = "{\"permissions\":[\"DEVICE_WAKE\"]}";
		String revoke = "{\"permissions\":[]}";
		String device = "/api/devices/unknown/wake";

		session = new MockHttpSession();
		login("owner-id").andExpect(redirectedUrl("/api/auth/me"));
		var owner = session;
		mvc.perform(get(users).session(owner)).andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].googleSub").doesNotExist())
				.andExpect(jsonPath("$.data[?(@.id == '" + id + "')]").isNotEmpty());
		mvc.perform(put(statusPath).session(owner).contentType(MediaType.APPLICATION_JSON).content(active))
				.andExpect(status().isForbidden());
		update(owner, permissions, wake).andExpect(status().isConflict());
		update(owner, statusPath, active).andExpect(status().isOk())
				.andExpect(jsonPath("$.data.permissions", org.hamcrest.Matchers.containsInAnyOrder(
						"FILE_READ", "FILE_UPLOAD", "FILE_DELETE", "CALENDAR")));
		update(owner, permissions, "{\"permissions\":[\"OWNER\"]}").andExpect(status().isBadRequest());
		update(owner, users + "/" + UUID.randomUUID() + "/status", active).andExpect(status().isNotFound());

		session = new MockHttpSession();
		login(subject).andExpect(redirectedUrl("/api/auth/me"));
		mvc.perform(get("/api/auth/me").session(session)).andExpect(jsonPath("$.data").value("MEMBER"));
		mvc.perform(get(users).session(session)).andExpect(status().isForbidden());
		update(session, permissions, wake).andExpect(status().isForbidden());
		mvc.perform(get("/api/devices").session(session)).andExpect(status().isForbidden());
		mvc.perform(post(device).session(session).with(csrf()).header("X-Wake-Request", "true"))
				.andExpect(status().isForbidden());

		mvc.perform(get("/api/calendar/status").session(session)).andExpect(status().isOk());
		mvc.perform(post("/api/calendar/connect").session(session).with(csrf())).andExpect(status().isOk());
		mvc.perform(get("/api/admin/health").session(session)).andExpect(status().isForbidden());
		mvc.perform(get("/api/admin/health/summary").session(session)).andExpect(status().isForbidden());
		mvc.perform(get("/api/calendar/today").session(session)).andExpect(status().is(428));
		mvc.perform(post("/api/calendar/connect").session(session)).andExpect(status().isForbidden());
		mvc.perform(get("/api/files/account").session(session)).andExpect(status().isOk());
		mvc.perform(get("/api/files/list").session(session)).andExpect(status().is(428));
		mvc.perform(get("/api/files/preview?path=photo.jpg").session(session)).andExpect(status().is(428));
		mvc.perform(get("/api/files/recent").session(session)).andExpect(status().is(428));
		mvc.perform(post("/api/files/connect").session(session)).andExpect(status().isForbidden());
		mvc.perform(post("/api/files/share").session(session).with(csrf())).andExpect(status().isForbidden());
		String item = "{\"path\":\"a\",\"destination\":\"b\"}";
		for (String path : new String[]{"/api/files/folder", "/api/files/move"}) {
			mvc.perform(post(path).session(session)).andExpect(status().isForbidden());
			mvc.perform(post(path).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
					.content(item)).andExpect(status().is(428));
		}
		update(owner, permissions, "{\"permissions\":[\"FILE_READ\",\"FILE_UPLOAD\"]}").andExpect(status().isOk());
		mvc.perform(post("/api/files/move").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
				.content(item)).andExpect(status().isForbidden());
		var account = members.storage(subject);
		org.mockito.Mockito.verify(cloud).provision(account.login(), 5);
		update(owner, statusPath, active).andExpect(status().isOk());
		org.mockito.Mockito.verify(cloud).provision(account.login(), 5);
		update(owner, permissions, "{\"permissions\":[\"FILE_READ\"],\"quotaGb\":0}").andExpect(status().isBadRequest());
		update(owner, permissions, "{\"permissions\":[\"FILE_READ\"],\"quotaGb\":8}").andExpect(status().isOk());
		org.mockito.Mockito.verify(cloud).quota(account.login(), 8);
		mvc.perform(get("/api/files/account").session(session)).andExpect(jsonPath("$.data.storage.quotaGb").value(8));
		for (int code : new int[]{200, 409}) {
			mvc.perform(post("/api/files/setup").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
					.content("{\"password\":\"example-password-123!\"}")).andExpect(status().is(code));
		}
		org.mockito.Mockito.verify(cloud).password(account.login(), "example-password-123!");
		update(owner, permissions, wake).andExpect(status().isOk());
		mvc.perform(get("/api/calendar/status").session(session)).andExpect(status().isForbidden());
		mvc.perform(get("/api/files/list").session(session)).andExpect(status().isForbidden());
		mvc.perform(get("/api/files/preview?path=photo.jpg").session(session)).andExpect(status().isForbidden());
		mvc.perform(get("/api/files/recent").session(session)).andExpect(status().isForbidden());
		mvc.perform(get("/api/files/account").session(session)).andExpect(status().isForbidden());
		mvc.perform(put("/api/files/upload").session(session).with(csrf())).andExpect(status().isForbidden());
		mvc.perform(post("/api/files/delete").session(session).with(csrf())).andExpect(status().isForbidden());
		mvc.perform(get("/api/auth/permissions").session(session)).andExpect(jsonPath("$.data[0]").value("DEVICE_WAKE"));
		mvc.perform(post(device).session(session).with(csrf()).header("X-Wake-Request", "true"))
				.andExpect(status().isNotFound());
		mvc.perform(get("/api/devices").session(session)).andExpect(status().isForbidden());
		update(owner, permissions, "{\"permissions\":[\"DEVICE_STATUS\"]}").andExpect(status().isOk());
		mvc.perform(get("/api/devices").session(session)).andExpect(status().isOk());
		mvc.perform(post(device).session(session).with(csrf()).header("X-Wake-Request", "true"))
				.andExpect(status().isForbidden());
		update(owner, permissions, revoke).andExpect(status().isOk());
		mvc.perform(get("/api/devices").session(session)).andExpect(status().isForbidden());

		update(owner, statusPath, "{\"status\":\"BLOCKED\"}").andExpect(status().isOk());
		mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isForbidden());
		session = new MockHttpSession();
		login(subject).andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("FORBIDDEN"));
		org.mockito.Mockito.verify(cloud).enable(account.login(), false);
		update(owner, statusPath, active).andExpect(jsonPath("$.data.quotaGb").value(8));
		org.mockito.Mockito.verify(cloud).enable(account.login(), true);
	}

	@Test
	void ownerCanAssignLoginAndRenameWithoutChangingIdentity() throws Exception {
		var subject = UUID.randomUUID().toString();
		var id = members.register(subject).id();
		var path = "/api/admin/users/" + id;
		login("owner-id").andExpect(redirectedUrl("/api/auth/me"));
		update(session, path + "/status", """
				{"status":"ACTIVE","cloudId":"../invalid"}
				""").andExpect(status().isBadRequest());
		String approval = """
				{"status":"ACTIVE","cloudId":"friend01","displayName":"여름","quotaGb":7}
				""";
		update(session, path + "/status", approval).andExpect(status().isOk())
				.andExpect(jsonPath("$.data.displayName").value("여름"))
				.andExpect(jsonPath("$.data.cloudId").value("friend01"));
		var second = members.register(UUID.randomUUID().toString()).id();
		update(session, "/api/admin/users/" + second + "/status", approval).andExpect(status().isConflict());
		update(session, path + "/status", approval.replace("friend01", "friend02")).andExpect(status().isConflict());
		update(session, path + "/permissions", """
				{"permissions":["FILE_READ"],"displayName":"여름 친구"}
				""").andExpect(status().isOk());
		org.mockito.Mockito.verify(cloud).create("friend01", 7);
		org.mockito.Mockito.verify(cloud).displayName("friend01", "여름 친구");
		assertEquals("friend01", members.storage(subject).login());
		assertEquals("여름 친구", members.storage(subject).displayName());
	}

	@Test
	void failedApprovalRetainsReservationAndLocalBlockSurvivesOutage() {
		var subject = UUID.randomUUID().toString();
		var id = members.register(subject).id();
		members.reserve(id, null, null);
		var failure = new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_GATEWAY);
		org.mockito.Mockito.doThrow(failure).doNothing().when(cloud).provision(any(), org.mockito.ArgumentMatchers.eq(4));
		org.junit.jupiter.api.Assertions.assertThrows(failure.getClass(),
				() -> members.changeStatus(id, MemberService.Status.ACTIVE, 4, null));
		assertEquals(MemberService.Status.PENDING, members.register(subject).status());
		members.reserve(id, null, null);
		members.changeStatus(id, MemberService.Status.ACTIVE, 4, null);
		String login = members.storage(subject).login();
		org.mockito.Mockito.verify(cloud, org.mockito.Mockito.times(2)).provision(login, 4);
		org.mockito.Mockito.doThrow(failure).doNothing().when(cloud).enable(login, false);
		var blocked = members.changeStatus(id, MemberService.Status.BLOCKED, null, null);
		assertEquals(true, blocked.disablePending());
		assertEquals(false, members.allows(subject, null));
		assertEquals(false, members.changeStatus(id, MemberService.Status.BLOCKED, null, null).disablePending());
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

	@Test
	void calendarRequiresOwnerAndCsrf() throws Exception {
		mvc.perform(get("/api/calendar/status")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/admin/health")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/admin/health/summary")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/calendar/today")).andExpect(status().isUnauthorized());
		login("owner-id").andExpect(redirectedUrl("/api/auth/me"));
		mvc.perform(get("/api/calendar/status").session(session)).andExpect(jsonPath("$.data").value(false));
		mvc.perform(post("/api/calendar/connect").session(session)).andExpect(status().isForbidden());
		mvc.perform(post("/api/calendar/connect").session(session).with(csrf())).andExpect(status().isOk());
		mvc.perform(get("/api/calendar/events?month=2027-01").session(session)).andExpect(status().is(428));
	}
}
