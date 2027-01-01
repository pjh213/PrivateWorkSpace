package com.pjh213.privateworkspace.calendar;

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
	private final String clientId;
	private final String secret;
	private final String callback;

	private record Pending(String subject, String state, String verifier, Instant expires) {}
	private record Access(String subject, String token, Instant expires) {}

	CalendarController(GoogleCalendar google, @Value("${GOOGLE_CLIENT_ID:}") String clientId,
			@Value("${GOOGLE_CLIENT_SECRET:}") String secret,
			@Value("${GOOGLE_REDIRECT_URI:http://localhost:8080/login/oauth2/code/google}") String redirect) {
		this.google = google;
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
		var value = (Access) session.getAttribute(ACCESS);
		return value != null && value.subject.equals(user.getName()) && value.expires.isAfter(Instant.now()) ? value : null;
	}

	@GetMapping("/status")
	ApiResponse<Boolean> status(HttpSession session, Principal user) {
		return ok(access(session, user) != null);
	}

	@PostMapping("/connect")
	ApiResponse<String> connect(HttpSession session, Principal user) throws java.security.NoSuchAlgorithmException {
		if (clientId.isBlank() || secret.isBlank()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		var pending = new Pending(user.getName(), random(), random(), Instant.now().plusSeconds(600));
		session.setAttribute(PENDING, pending);
		String challenge = BASE64.encodeToString(MessageDigest.getInstance("SHA-256")
				.digest(pending.verifier.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
		return ok("https://accounts.google.com/o/oauth2/v2/auth?" + form(Map.of(
				"client_id", clientId, "redirect_uri", callback, "scope", "openid " + SCOPE,
				"response_type", "code", "state", pending.state, "code_challenge", challenge,
				"code_challenge_method", "S256", "prompt", "select_account", "access_type", "online")));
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
			session.setAttribute(ACCESS, new Access(pending.subject, token, Instant.now().plusSeconds(ttl)));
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
	ApiResponse<Boolean> disconnect(HttpSession session) {
		session.removeAttribute(ACCESS);
		session.removeAttribute(PENDING);
		return ok(true);
	}

	private String token(HttpSession session, Principal user) {
		var value = access(session, user);
		if (value == null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED);
		return value.token;
	}

	@GetMapping("/today")
	ApiResponse<Events.Agenda> today(HttpSession session, Principal user) {
		var now = Instant.now();
		var page = google.events(token(session, user), "GET", "?" + form(Events.today(now)), null, null);
		return ok(Events.agenda(Events.page(page), now));
	}

	@GetMapping("/events")
	ApiResponse<Events.Page> list(HttpSession session, Principal user, @RequestParam String month,
			@RequestParam(defaultValue = "") String page) {
		var params = Events.query(month, page);
		return ok(Events.page(google.events(token(session, user), "GET", "?" + form(params), null, null)));
	}

	@PostMapping("/events")
	ApiResponse<Boolean> create(HttpSession session, Principal user, @RequestBody Events.Edit edit) {
		google.events(token(session, user), "POST", "", edit.body(), null);
		return ok(true);
	}

	@PutMapping("/events/{id}")
	ApiResponse<Boolean> update(HttpSession session, Principal user, @PathVariable String id,
			@RequestHeader("If-Match") String etag, @RequestBody Events.Edit edit) {
		google.events(token(session, user), "PATCH", Events.target(id, etag), edit.body(), etag);
		return ok(true);
	}

	@DeleteMapping("/events/{id}")
	ApiResponse<Boolean> delete(HttpSession session, Principal user, @PathVariable String id,
			@RequestHeader("If-Match") String etag) {
		google.events(token(session, user), "DELETE", Events.target(id, etag), null, etag);
		return ok(true);
	}
}
