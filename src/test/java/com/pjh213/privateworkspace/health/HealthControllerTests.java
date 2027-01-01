package com.pjh213.privateworkspace.health;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

class HealthControllerTests {
	@TempDir Path dir;
	private final ObjectMapper mapper = new ObjectMapper();

	@Test
	void missingMalformedOrUnrecognizedReportsAreUnavailable() throws Exception {
		Path file = dir.resolve("report.json");
		var api = new HealthController(file.toString(), mapper);
		assertEquals(503, assertThrows(ResponseStatusException.class, api::health).getStatusCode().value());
		Files.writeString(file, "{");
		assertThrows(ResponseStatusException.class, api::health);
		write(file, 20, "private-log");
		assertThrows(ResponseStatusException.class, api::health);
		Files.write(file, new byte[524289]);
		assertThrows(ResponseStatusException.class, api::health);
	}

	@Test
	void reportIncludesIncidentsAndDistinguishesStaleResults() throws Exception {
		Path file = dir.resolve("report.json");
		var api = new HealthController(file.toString(), mapper);
		write(file, 10, "api");
		var result = api.health().data();
		assertFalse(result.stale());
		assertEquals(result.samples().getFirst(), api.summary().data().latest());
		assertFalse(result.samples().getFirst().checks().get("api"));
		assertEquals(1, result.changes().size());
		write(file, 900, "api");
		assertTrue(api.health().data().stale());
		assertTrue(api.summary().data().stale());
	}

	private void write(Path file, int age, String code) throws Exception {
		long at = Instant.now().getEpochSecond() - age;
		Map<String, Boolean> checks = new HashMap<>();
		for (String check : "ct100 ct101 ct102 backend database deploy proxy dns tls website api cloud cloudDb redis cron storage rootSpace usbSpace".split(" ")) {
			checks.put(check, !check.equals("api"));
		}
		var sample = new HealthController.Sample(at, checks, 31, 20, new HealthController.Counts(1, 0, 0));
		var event = new HealthController.Change(at, code, false);
		Files.write(file, mapper.writeValueAsBytes(new HealthController.Report(List.of(sample), List.of(event))));
	}
}
