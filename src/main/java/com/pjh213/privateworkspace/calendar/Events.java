package com.pjh213.privateworkspace.calendar;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

final class Events {
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss");

	private static ResponseStatusException invalid() {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST);
	}

	static String target(String id, String etag) {
		if (!id.matches("[a-zA-Z0-9_-]{1,1024}") || !etag.matches("\"[a-zA-Z0-9_-]{1,128}\"")) throw invalid();
		return "/" + id;
	}

	static Map<String, String> query(String month, String page) {
		if (!month.matches("[1-9][0-9]{3}-[0-9]{2}") || page.length() > 2048) throw invalid();
		try {
			var start = YearMonth.parse(month).atDay(1).atStartOfDay(SEOUL);
			var params = range(start, start.plusMonths(1));
			if (!page.isEmpty()) params.put("pageToken", page);
			return params;
		} catch (DateTimeException ex) {
			throw invalid();
		}
	}

	private static Map<String, String> range(ZonedDateTime start, ZonedDateTime end) {
		return new HashMap<>(Map.of("singleEvents", "true", "orderBy", "startTime",
				"timeMin", start.toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
				"timeMax", end.toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
				"timeZone", SEOUL.getId(), "maxResults", "250",
				"fields", "nextPageToken,items(id,etag,summary,location,start,end,recurringEventId,eventType,locked)"));
	}

	static Map<String, String> today(Instant now) {
		var start = now.atZone(SEOUL).toLocalDate().atStartOfDay(SEOUL);
		return range(start, start.plusDays(1));
	}

	record Preview(String title, String start, String end, boolean allDay) {}
	record Agenda(List<Preview> items, boolean more) {}

	static Agenda agenda(Page page, Instant now) {
		String localNow = now.atZone(SEOUL).format(LOCAL);
		var upcoming = page.items.stream().filter(e -> e.allDay || e.end.compareTo(localNow) > 0).toList();
		var selected = upcoming.isEmpty() ? page.items.subList(Math.max(0, page.items.size() - 3), page.items.size()) : upcoming;
		var items = selected.stream().limit(3).map(e -> new Preview(e.title, e.start, e.end, e.allDay)).toList();
		return new Agenda(items, page.items.size() > items.size() || !page.next.isEmpty());
	}

	record Edit(String title, String location, String start, String end, boolean allDay) {
		Map<String, Object> body() {
			if (title == null || title.isBlank() || title.length() > 512 || location == null
					|| location.length() > 1024 || start == null || end == null) throw invalid();
			try {
				Map<String, String> from;
				Map<String, String> to;
				if (allDay) {
					var first = LocalDate.parse(start);
					var last = LocalDate.parse(end);
					if (last.isBefore(first)) throw invalid();
					from = Map.of("date", first.toString());
					to = Map.of("date", last.plusDays(1).toString());
				} else {
					var first = LocalDateTime.parse(start);
					var last = LocalDateTime.parse(end);
					if (!last.isAfter(first)) throw invalid();
					from = timed(first);
					to = timed(last);
				}
				return Map.of("summary", title.strip(), "location", location, "start", from, "end", to);
			} catch (DateTimeException ex) {
				throw invalid();
			}
		}

		private Map<String, String> timed(LocalDateTime value) {
			return Map.of("dateTime", value.atZone(SEOUL).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
					"timeZone", SEOUL.getId());
		}
	}

	record Item(String id, String etag, String title, String location, String start, String end,
			boolean allDay, boolean recurring, boolean readOnly) {}
	record Page(List<Item> items, String next) {}

	private static String local(JsonNode date) {
		return OffsetDateTime.parse(date.path("dateTime").asString()).atZoneSameInstant(SEOUL).format(LOCAL);
	}

	static Page page(JsonNode response) {
		var items = new ArrayList<Item>();
		for (var event : response.path("items")) {
			var start = event.path("start");
			var end = event.path("end");
			boolean allDay = start.has("date");
			String from = allDay ? start.path("date").asString() : local(start);
			String to = allDay ? LocalDate.parse(end.path("date").asString()).minusDays(1).toString() : local(end);
			items.add(new Item(event.path("id").asString(), event.path("etag").asString(""),
					event.path("summary").asString(""), event.path("location").asString(""), from, to,
					allDay, event.has("recurringEventId"),
					event.path("locked").asBoolean(false) || !"default".equals(event.path("eventType").asString("default"))));
		}
		return new Page(items, response.path("nextPageToken").asString(""));
	}
}
