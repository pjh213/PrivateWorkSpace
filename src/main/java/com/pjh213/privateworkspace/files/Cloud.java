package com.pjh213.privateworkspace.files;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;

import javax.xml.parsers.DocumentBuilderFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;
import org.w3c.dom.Element;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
final class Cloud {
	final String origin;
	final ObjectMapper json;
	private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
			.followRedirects(HttpClient.Redirect.NEVER).build();

	Cloud(@Value("${NEXTCLOUD_URL:}") String url, ObjectMapper json) {
		this.json = json;
		origin = url.strip().replaceFirst("/$", "");
		if (!origin.isEmpty() && !origin.matches("https://[a-zA-Z0-9.-]+")) {
			throw new IllegalArgumentException("NEXTCLOUD_URL requires an HTTPS origin");
		}
	}

	HttpRequest.Builder request(String endpoint) {
		if (origin.isEmpty()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		return HttpRequest.newBuilder(URI.create(origin + endpoint)).timeout(Duration.ofMinutes(3))
				.header("User-Agent", "PrivateWorkSpace").header("OCS-APIRequest", "true");
	}

	static String basic(String name, String password) {
		return "Basic " + Base64.getEncoder().encodeToString((name + ":" + password).getBytes(UTF_8));
	}

	static String form(String value) {
		return URLEncoder.encode(value, UTF_8);
	}

	static String encode(String path) {
		if (path == null || path.length() > 2048) throw invalid();
		return Arrays.stream(path.split("/", -1)).map(segment -> {
			if (segment.isBlank() || segment.equals(".") || segment.equals("..") || segment.contains("\\")
					|| segment.chars().anyMatch(Character::isISOControl)) throw invalid();
			return UriUtils.encode(segment, UTF_8);
		}).collect(Collectors.joining("/"));
	}

	static ResponseStatusException invalid() {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST);
	}

	static ResponseStatusException failed() {
		return new ResponseStatusException(HttpStatus.BAD_GATEWAY);
	}

	HttpResponse<InputStream> send(HttpRequest.Builder builder) {
		try {
			return client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw failed();
		} catch (IOException e) {
			throw failed();
		}
	}

	static void check(int status) {
		if (status >= 200 && status < 300) return;
		throw new ResponseStatusException(switch (status) {
			case 401 -> HttpStatus.PRECONDITION_REQUIRED;
			case 400, 403, 404, 409, 412, 413, 429, 507 -> HttpStatus.valueOf(status);
			default -> HttpStatus.BAD_GATEWAY;
		});
	}

	byte[] bytes(HttpRequest.Builder request) {
		var response = send(request);
		try (var body = response.body()) {
			check(response.statusCode());
			int limit = 2 * 1024 * 1024;
			byte[] data = body.readNBytes(limit + 1);
			if (data.length > limit) throw failed();
			return data;
		} catch (IOException e) {
			throw failed();
		}
	}

	JsonNode data(HttpRequest.Builder request) {
		byte[] data = bytes(request);
		try {
			return json.readTree(data);
		} catch (RuntimeException ex) {
			throw failed();
		}
	}

	record Recent(String name, String path, long modified) {}

	static List<Recent> recent(JsonNode response) {
		if (response == null || !response.path("files").isArray()) throw failed();
		var items = new java.util.ArrayList<Recent>();
		for (var file : response.path("files")) {
			if (!"file".equals(file.path("type").asString(""))) continue;
			String name = file.path("name").asString("");
			String folder = file.path("path").asString("");
			long modified = file.path("mtime").asLong(0);
			if (!folder.startsWith("/") || name.isBlank() || name.contains("/") || modified <= 0) continue;
			String path = folder.equals("/") ? name : folder.substring(1) + "/" + name;
			try {
				encode(path);
				items.add(new Recent(name, path, modified));
			} catch (ResponseStatusException invalidPath) {
				// Ignore individual names that cannot be served by our download API.
			}
		}
		return items.stream().sorted(java.util.Comparator.comparingLong(Recent::modified).reversed())
				.limit(3).toList();
	}

	record Entry(String name, boolean folder, long size, String modified) {}

	static List<Entry> parse(byte[] xml, String parent) {
		try {
			var factory = DocumentBuilderFactory.newInstance();
			factory.setNamespaceAware(true);
			factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
			factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
			var document = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(xml));
			var rows = document.getElementsByTagNameNS("DAV:", "response");
			var entries = new java.util.ArrayList<Entry>();
			for (int i = 0; i < rows.getLength(); i++) {
				var row = (Element) rows.item(i);
				String href = row.getElementsByTagNameNS("DAV:", "href").item(0).getTextContent();
				String path = URI.create(href).getPath().replaceFirst("/$", "");
				if (!path.startsWith(parent + "/")) continue;
				String name = path.substring(parent.length() + 1);
				if (name.isBlank() || name.contains("/")) continue;
				var modified = row.getElementsByTagNameNS("DAV:", "getlastmodified").item(0);
				var size = row.getElementsByTagNameNS("DAV:", "getcontentlength").item(0);
				boolean folder = row.getElementsByTagNameNS("DAV:", "collection").getLength() > 0;
				entries.add(new Entry(name, folder, size == null || size.getTextContent().isBlank()
						? 0 : Long.parseLong(size.getTextContent()),
						modified == null ? null : modified.getTextContent()));
			}
			return entries;
		} catch (Exception ex) {
			throw failed();
		}
	}
}
