package com.pjh213.privateworkspace.calendar;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
class GoogleCalendar {
	static final String SCOPE = "https://www.googleapis.com/auth/calendar.events.owned";
	private static final String EVENTS = "https://www.googleapis.com/calendar/v3/calendars/primary/events";
	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6))
			.followRedirects(HttpClient.Redirect.NEVER).build();
	private final ObjectMapper mapper;

	GoogleCalendar(ObjectMapper mapper) {
		this.mapper = mapper;
	}

	static String form(Map<String, String> fields) {
		return fields.entrySet().stream().map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), UTF_8))
				.collect(Collectors.joining("&"));
	}

	JsonNode exchange(Map<String, String> fields) {
		return send(HttpRequest.newBuilder(URI.create("https://oauth2.googleapis.com/token"))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(form(fields))));
	}

	String subject(String token) {
		return send(HttpRequest.newBuilder(URI.create("https://openidconnect.googleapis.com/v1/userinfo"))
				.header("Authorization", "Bearer " + token)).path("sub").asString("");
	}

	JsonNode events(String token, String method, String suffix, Object body, String etag) {
		var request = HttpRequest.newBuilder(URI.create(EVENTS + suffix))
				.header("Authorization", "Bearer " + token);
		if (etag != null) request.header("If-Match", etag);
		if (body != null) request.header("Content-Type", "application/json");
		return send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
				: HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body))));
	}

	static final class Revoked extends ResponseStatusException {
		Revoked() { super(HttpStatus.PRECONDITION_REQUIRED); }
	}

	private JsonNode send(HttpRequest.Builder request) {
		try {
			var response = http.send(request.timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofByteArray());
			int code = response.statusCode();
			if (code == 204) return mapper.createObjectNode();
			if (code >= 200 && code < 300) return mapper.readTree(response.body());
			if (code == 400 && "oauth2.googleapis.com".equals(response.uri().getHost())
					&& "invalid_grant".equals(mapper.readTree(response.body()).path("error").asString("")))
				throw new Revoked();
			throw new ResponseStatusException(switch (code) {
				case 401 -> HttpStatus.PRECONDITION_REQUIRED;
				case 403 -> HttpStatus.FAILED_DEPENDENCY;
				case 404, 410, 412 -> HttpStatus.CONFLICT;
				case 400, 429 -> HttpStatus.valueOf(code);
				default -> HttpStatus.BAD_GATEWAY;
			});
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
		} catch (IOException | tools.jackson.core.JacksonException ex) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
		}
	}
}
