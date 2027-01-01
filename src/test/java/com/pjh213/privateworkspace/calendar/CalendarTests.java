package com.pjh213.privateworkspace.calendar;

import java.net.URI;
import java.util.Map;
import java.security.Principal;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CalendarTests {
	private final GoogleCalendar google = mock(GoogleCalendar.class);
	private final CalendarController api = new CalendarController(google, "client", "secret",
			"https://example.org/login/oauth2/code/google");
	private final MockHttpSession session = new MockHttpSession();
	private final Principal owner = () -> "owner";
	private final ObjectMapper mapper = new ObjectMapper();

	private String begin() throws Exception {
		String url = api.connect(session, owner).data();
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
				"scope", GoogleCalendar.SCOPE, "expires_in", 3600)));
		when(google.subject("test")).thenReturn("another");
		assertEquals(URI.create("/#calendar-mismatch"), api.callback(session, owner, state, "code").getHeaders().getLocation());
		assertFalse(api.status(session, owner).data());
		api.callback(session, owner, state, "code");
		verify(google, times(1)).exchange(anyMap());
	}

	@Test
	void accessLimitedToAuthorizingSessionAndSubject() throws Exception {
		when(google.exchange(anyMap())).thenReturn(mapper.valueToTree(Map.of("access_token", "test",
				"scope", GoogleCalendar.SCOPE, "expires_in", 3600)));
		when(google.subject("test")).thenReturn("owner");
		api.callback(session, owner, begin(), "code");
		assertTrue(api.status(session, owner).data());
		assertFalse(api.status(session, () -> "other").data());
		assertFalse(api.status(new MockHttpSession(), owner).data());
		api.disconnect(session);
		assertFalse(api.status(session, owner).data());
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
}
