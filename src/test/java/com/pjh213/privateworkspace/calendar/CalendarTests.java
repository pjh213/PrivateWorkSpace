package com.pjh213.privateworkspace.calendar;

import java.net.URI;
import com.pjh213.privateworkspace.connection.Connections;
import java.util.Map;
import java.security.Principal;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@org.springframework.boot.test.context.SpringBootTest
@org.springframework.transaction.annotation.Transactional
class CalendarTests {
	@org.springframework.beans.factory.annotation.Autowired Connections connections;
	private final GoogleCalendar google = mock(GoogleCalendar.class);
	private CalendarController api;

	@org.junit.jupiter.api.BeforeEach
	void setup() {
		api = new CalendarController(google, connections, "client", "secret",
				"https://example.org/login/oauth2/code/google");
	}
	private final MockHttpSession session = new MockHttpSession();
	private final Principal owner = () -> "owner";
	private final ObjectMapper mapper = new ObjectMapper();

	private String begin() throws Exception {
		String url = api.connect(session, owner).data();
		assertTrue(url.contains("access_type=offline"));
		assertTrue(url.contains("code_challenge_method=S256"));
		assertTrue(url.contains("example.org%2Fapi%2Fcalendar%2Fcallback"));
		assertFalse(url.contains("secret"));
		return UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("state");
	}

	@Test
	void rejectsForgedStateAndMismatchedAccountAndReplay() throws Exception {
		String state = begin();
		api.callback(session, owner, "wrong", "code");
		verifyNoInteractions(google);
		when(google.exchange(anyMap())).thenReturn(mapper.valueToTree(Map.of("access_token", "test",
				"refresh_token", "renew", "scope", GoogleCalendar.SCOPE, "expires_in", 3600)));
		when(google.subject("test")).thenReturn("another");
		assertEquals(URI.create("/#calendar-mismatch"), api.callback(session, owner, state, "code").getHeaders().getLocation());
		assertFalse(api.status(session, owner).data());
		api.callback(session, owner, state, "code");
		verify(google, times(1)).exchange(anyMap());
	}

	@Test
	void restoresOnlySameSubjectAndDisconnectsAcrossSessions() throws Exception {
		when(google.exchange(anyMap())).thenReturn(mapper.valueToTree(Map.of("access_token", "test",
				"refresh_token", "renew", "scope", GoogleCalendar.SCOPE, "expires_in", 3600)));
		when(google.subject("test")).thenReturn("owner");
		api.callback(session, owner, begin(), "code");
		assertTrue(api.status(session, owner).data());
		assertFalse(api.status(session, () -> "other").data());
		var second = new MockHttpSession();
		assertTrue(api.status(second, owner).data());
		verify(google).exchange(argThat(fields -> "renew".equals(fields.get("refresh_token"))));
		api.disconnect(second, owner);
		assertFalse(api.status(session, owner).data());
	}

	@Test
	void transientFailurePreservesConnectionButRevokedGrantClearsIt() {
		var provider = Connections.Provider.CALENDAR;
		connections.add("owner", provider, "refresh");
		when(google.exchange(anyMap()))
				.thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.BAD_GATEWAY))
				.thenThrow(new GoogleCalendar.Revoked());
		assertThrows(ResponseStatusException.class, () -> api.status(session, owner));
		assertNotNull(connections.find("owner", provider));
		assertFalse(api.status(session, owner).data());
		assertNull(connections.find("owner", provider));
	}

	@Test
	void separateAccountsRefreshWithTheirOwnGrant() {
		connections.add("first", Connections.Provider.CALENDAR, "token-one");
		connections.add("second", Connections.Provider.CALENDAR, "token-two");
		when(google.exchange(anyMap())).thenReturn(mapper.valueToTree(Map.of("access_token","access","expires_in",3600)));
		assertTrue(api.status(session, () -> "first").data());
		assertTrue(api.status(session, () -> "second").data());
		verify(google).exchange(argThat(fields -> "token-one".equals(fields.get("refresh_token"))));
		verify(google).exchange(argThat(fields -> "token-two".equals(fields.get("refresh_token"))));
		api.disconnect(session, () -> "first");
		assertNull(connections.find("first", Connections.Provider.CALENDAR));
		assertNotNull(connections.find("second", Connections.Provider.CALENDAR));
	}

	@Test
	void monthAndAllDayEndAreExclusiveInGoogle() {
		assertEquals("2028-03-01T00:00:00+09:00", Events.query("2028-02", "").get("timeMax"));
		var edit = new Events.Edit("휴일", "", "2028-02-29", "2028-02-29", true);
		assertEquals(Map.of("date", "2028-03-01"), edit.body().get("end"));
		var page = Events.page(mapper.readTree("""
				{"nextPageToken":"next","items":[
				  {"id":"a","start":{"date":"2028-02-29"},"end":{"date":"2028-03-01"}},
				  {"id":"b","start":{"dateTime":"2028-02-28T16:00:00Z"},"end":{"dateTime":"2028-02-28T17:00:00Z"}}
				]}
				"""));
		assertEquals("2028-02-29", page.items().getFirst().end());
		assertEquals("2028-02-29T01:00:00", page.items().getLast().start());
		assertEquals("next", page.next());
	}

	@Test
	void rejectsBadInputAndWildcardPreconditions() {
		assertThrows(ResponseStatusException.class, () -> Events.target("x", "*"));
		assertThrows(ResponseStatusException.class, () -> Events.target("../", "\"123\""));
		assertEquals("/abc_20280101T110000Z", Events.target("abc_20280101T110000Z", "\"123\""));
		assertThrows(ResponseStatusException.class, () -> new Events.Edit("x", "", "2027-01-01T11:00",
				"2027-01-01T10:00", false).body());
	}

	@Test
	void todayUsesKoreanMidnightAndPrioritizesUpcomingEvents() {
		var now = java.time.Instant.parse("2027-12-31T16:00:00Z");
		assertEquals("2028-01-01T00:00:00+09:00", Events.today(now).get("timeMin"));
		assertEquals("2028-01-02T00:00:00+09:00", Events.today(now).get("timeMax"));
		var page = Events.page(mapper.readTree("""
				{"items":[
				  {"id":"day","start":{"date":"2028-01-01"},"end":{"date":"2028-01-02"}},
				  {"id":"past","start":{"dateTime":"2027-12-31T15:00:00Z"},"end":{"dateTime":"2027-12-31T16:00:00Z"}},
				  {"id":"next","summary":"회의","start":{"dateTime":"2027-12-31T17:00:00Z"},"end":{"dateTime":"2027-12-31T18:00:00Z"}}
				]}
				"""));
		var agenda = Events.agenda(page, now);
		assertTrue(agenda.more());
		assertEquals(2, agenda.items().size());
		assertTrue(agenda.items().getFirst().allDay());
		assertEquals("회의", agenda.items().getLast().title());
	}
}
