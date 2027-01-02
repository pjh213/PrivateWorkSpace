package com.pjh213.privateworkspace.calendar;

import com.pjh213.privateworkspace.connection.Connections;
import static com.pjh213.privateworkspace.connection.Connections.Provider.CALENDAR;
import java.util.UUID;
import java.net.URI;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;

import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.pjh213.privateworkspace.global.ApiResponse;
import static com.pjh213.privateworkspace.global.ApiResponse.ok;
import static com.pjh213.privateworkspace.calendar.GoogleCalendar.*;

@RestController
@RequestMapping("/api/calendar")
class CalendarController {
	private static final String PENDING = "calendar.pending";
	private static final String ACCESS = "calendar.access";
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();
	private final GoogleCalendar google;
	private final Connections connections;
	private final String clientId;
	private final String secret;
	private final String callback;

	private record Pending(String subject, String state, String verifier, Instant expires) {}
	private record Access(UUID revision, String token, Instant expires) {}

	CalendarController(GoogleCalendar google, Connections connections, @Value("${GOOGLE_CLIENT_ID:}") String clientId,
			@Value("${GOOGLE_CLIENT_SECRET:}") String secret,
			@Value("${GOOGLE_REDIRECT_URI:http://localhost:8080/login/oauth2/code/google}") String redirect) {
		this.google = google;
		this.connections = connections;
		this.clientId = clientId;
		this.secret = secret;
		this.callback = URI.create(redirect).resolve("/api/calendar/callback").toString();
	}

	private static String random() {
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		return BASE64.encodeToString(bytes);
	}

	private Access access(HttpSession session, Principal user) {
		String subject = user.getName();
		var saved = connections.find(subject, CALENDAR);
		if (saved == null) return null;
		var cached = (Access) session.getAttribute(ACCESS);
		if (cached != null && cached.revision.equals(saved.revision()) && cached.expires.isAfter(Instant.now()))
			return cached;
		try {
			var response = google.exchange(Map.of("client_id", clientId, "client_secret", secret,
					"grant_type", "refresh_token", "refresh_token", saved.value()));
			String token = response.path("access_token").asString("");
			long ttl = response.path("expires_in").asLong(0) - 30;
			if (token.isBlank() || ttl <= 0) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
			var renewed = new Access(saved.revision(), token, Instant.now().plusSeconds(ttl));
			session.setAttribute(ACCESS, renewed);
			return renewed;
		} catch (GoogleCalendar.Revoked ex) {
			connections.remove(subject, CALENDAR, saved.revision());
			session.removeAttribute(ACCESS);
			return null;
		}
	}

	@GetMapping("/status")
	ApiResponse<Boolean> status(HttpSession session, Principal user) {
		return ok(access(session, user) != null);
	}

	@PostMapping("/connect")
	ApiResponse<String> connect(HttpSession session, Principal user) throws java.security.NoSuchAlgorithmException {
		connections.requireKey();
		if (clientId.isBlank() || secret.isBlank()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		if (access(session, user) != null) throw new ResponseStatusException(HttpStatus.CONFLICT);
		var pending = new Pending(user.getName(), random(), random(), Instant.now().plusSeconds(600));
		session.setAttribute(PENDING, pending);
		String challenge = BASE64.encodeToString(MessageDigest.getInstance("SHA-256")
				.digest(pending.verifier.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
		return ok("https://accounts.google.com/o/oauth2/v2/auth?" + form(Map.of(
				"client_id", clientId, "redirect_uri", callback, "scope", "openid " + SCOPE,
				"response_type", "code", "state", pending.state, "code_challenge", challenge,
				"code_challenge_method", "S256", "prompt", "consent", "access_type", "offline")));
	}

	@GetMapping("/callback")
	ResponseEntity<Void> callback(HttpSession session, Principal user, @RequestParam(defaultValue = "") String state,
			@RequestParam(defaultValue = "") String code) {
		Pending pending;
		synchronized (session) {
			pending = (Pending) session.getAttribute(PENDING);
			if (pending == null || !pending.state.equals(state) || !pending.subject.equals(user.getName())
					|| !pending.expires.isAfter(Instant.now())) return back("expired");
			session.removeAttribute(PENDING);
		}
		if (code.isBlank()) return back("cancelled");
		try {
			var response = google.exchange(Map.of("client_id", clientId, "client_secret", secret,
					"code", code, "code_verifier", pending.verifier, "grant_type", "authorization_code",
					"redirect_uri", callback));
			String token = response.path("access_token").asString("");
			if (token.isBlank() || !Arrays.asList(response.path("scope").asString("").split(" ")).contains(SCOPE))
				return back("scope");
			if (!pending.subject.equals(google.subject(token))) return back("mismatch");
			long ttl = response.path("expires_in").asLong(0) - 30;
			if (ttl <= 0) return back("failed");
			String refresh = response.path("refresh_token").asString("");
			if (refresh.isBlank()) return back("failed");
			var revision = connections.add(pending.subject, CALENDAR, refresh);
			session.setAttribute(ACCESS, new Access(revision, token, Instant.now().plusSeconds(ttl)));
			return back("");
		} catch (ResponseStatusException ex) {
			return back("failed");
		}
	}

	private ResponseEntity<Void> back(String error) {
		return ResponseEntity.status(303).location(URI.create("/#calendar" + (error.isEmpty() ? "" : "-" + error)))
				.header("Referrer-Policy", "no-referrer").build();
	}

	@PostMapping("/disconnect")
	ApiResponse<Boolean> disconnect(HttpSession session, Principal user) {
		var saved = connections.find(user.getName(), CALENDAR);
		if (saved != null) connections.remove(user.getName(), CALENDAR, saved.revision());
		session.removeAttribute(ACCESS);
		session.removeAttribute(PENDING);
		return ok(true);
	}

	private tools.jackson.databind.JsonNode events(HttpSession session, Principal user, String method,
			String suffix, Object body, String etag) {
		var value = access(session, user);
		if (value == null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED);
		try {
			return google.events(value.token, method, suffix, body, etag);
		} catch (ResponseStatusException ex) {
			if (ex.getStatusCode() == HttpStatus.PRECONDITION_REQUIRED) {
				session.removeAttribute(ACCESS);
				// Refresh on the next read. Never retry a calendar write automatically.
			}
			throw ex;
		}
	}

	@GetMapping("/today")
	ApiResponse<Events.Agenda> today(HttpSession session, Principal user) {
		var now = Instant.now();
		var page = events(session, user, "GET", "?" + form(Events.today(now)), null, null);
		return ok(Events.agenda(Events.page(page), now));
	}

	@GetMapping("/events")
	ApiResponse<Events.Page> list(HttpSession session, Principal user, @RequestParam String month,
			@RequestParam(defaultValue = "") String page) {
		var params = Events.query(month, page);
		return ok(Events.page(events(session, user, "GET", "?" + form(params), null, null)));
	}

	@PostMapping("/events")
	ApiResponse<Boolean> create(HttpSession session, Principal user, @RequestBody Events.Edit edit) {
		events(session, user, "POST", "", edit.body(), null);
		return ok(true);
	}

	@PutMapping("/events/{id}")
	ApiResponse<Boolean> update(HttpSession session, Principal user, @PathVariable String id,
			@RequestHeader("If-Match") String etag, @RequestBody Events.Edit edit) {
		events(session, user, "PATCH", Events.target(id, etag), edit.body(), etag);
		return ok(true);
	}

	@DeleteMapping("/events/{id}")
	ApiResponse<Boolean> delete(HttpSession session, Principal user, @PathVariable String id,
			@RequestHeader("If-Match") String etag) {
		events(session, user, "DELETE", Events.target(id, etag), null, etag);
		return ok(true);
	}
}
