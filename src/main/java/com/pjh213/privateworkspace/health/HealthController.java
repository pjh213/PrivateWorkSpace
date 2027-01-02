package com.pjh213.privateworkspace.health;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.pjh213.privateworkspace.global.ApiResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@RestController
class HealthController {
	private static final Set<String> CHECKS = Set.of("ct100", "ct101", "ct102", "backend", "database",
			"deploy", "proxy", "dns", "tls", "website", "api", "cloud", "cloudDb", "redis",
			"cron", "storage", "rootSpace", "usbSpace");
	private static final int LIMIT = 512 * 1024;
	private final Path file;
	private final ObjectMapper mapper;

	HealthController(@Value("${PWS_HEALTH_REPORT:/var/lib/pws-health/report.json}") String file, ObjectMapper mapper) {
		this.file = Path.of(file);
		this.mapper = mapper;
	}

	record Counts(int app, int edge, int files) {}
	record Sample(long at, Map<String, Boolean> checks, int root, int usb, Counts errors) {
		boolean valid(long now) {
			return at > 0 && at <= now + 60 && checks != null && checks.keySet().equals(CHECKS)
					&& checks.values().stream().noneMatch(java.util.Objects::isNull)
					&& root >= 0 && root <= 100 && usb >= -1 && usb <= 100;
		}
	}
	record Change(long at, String code, boolean ok) {}
	record Report(List<Sample> samples, List<Change> changes) {}
	record Result(boolean stale, List<Sample> samples, List<Change> changes) {}

	record Summary(boolean stale, Sample latest) {}

	@GetMapping("/api/admin/health/summary")
	ApiResponse<Summary> summary() {
		var result = health().data();
		return ApiResponse.ok(new Summary(result.stale, result.samples.getFirst()));
	}

	@GetMapping("/api/admin/health")
	ApiResponse<Result> health() {
		if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw unavailable();
		try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
			byte[] bytes = input.readNBytes(LIMIT + 1);
			if (bytes.length > LIMIT) throw unavailable();
			Report report = mapper.readValue(bytes, Report.class);
			long now = Instant.now().getEpochSecond();
			if (report == null || report.samples == null || report.samples.isEmpty() || report.samples.size() > 288
					|| report.samples.stream().anyMatch(row -> row == null || !row.valid(now))
					|| report.changes == null || report.changes.size() > 200
					|| report.changes.stream().anyMatch(c -> c == null || c.code == null
							|| (!CHECKS.contains(c.code) && !"gap".equals(c.code)))) throw unavailable();
			return ApiResponse.ok(new Result(now - report.samples.getFirst().at > 720, report.samples, report.changes));
		} catch (IOException | tools.jackson.core.JacksonException ex) {
			throw unavailable();
		}
	}

	private ResponseStatusException unavailable() {
		return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
	}
}
