package com.pjh213.privateworkspace.files;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.security.Principal;
import java.time.LocalDate;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionBindingEvent;
import jakarta.servlet.http.HttpSessionBindingListener;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import static com.pjh213.privateworkspace.files.Cloud.*;
import static com.pjh213.privateworkspace.global.ApiResponse.ok;
import static java.net.http.HttpRequest.BodyPublishers.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import com.pjh213.privateworkspace.global.ApiResponse;

@RestController
@RequestMapping("/api/files")
class FileController {
	private static final String KEY = "nextcloud.connection";
	private final Cloud cloud;

	FileController(Cloud cloud) {
		this.cloud = cloud;
	}

	record Account(String name, boolean pending) {}
	record Target(String path) {}
	record Share(String path, String password) {}

	private final class Link implements HttpSessionBindingListener {
		final String subject;
		String token;
		String name;
		String auth;

		Link(String subject) {
			this.subject = subject;
		}

		@Override
		public synchronized void valueUnbound(HttpSessionBindingEvent event) {
			if (auth == null) return;
			try {
				cloud.bytes(cloud.request("/ocs/v2.php/core/apppassword").header("Authorization", auth)
						.timeout(java.time.Duration.ofSeconds(5)).DELETE());
			} catch (ResponseStatusException ignored) {
				// A disconnected server may require manual revocation in Nextcloud.
			} finally {
				auth = null;
			}
		}

		HttpRequest.Builder dav(String path) {
			String root = "/remote.php/dav/files/" + encode(name) + "/";
			return cloud.request(root + (path.isEmpty() ? "" : encode(path))).header("Authorization", auth);
		}
	}

	private Link link(HttpSession session, Principal user, boolean required) {
		var link = (Link) session.getAttribute(KEY);
		if (link != null && !link.subject.equals(user.getName())) {
			session.removeAttribute(KEY);
			link = null;
		}
		if (required && (link == null || link.auth == null)) {
			throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED);
		}
		return link;
	}

	@GetMapping("/account")
	ApiResponse<Account> account(HttpSession session, Principal user) {
		var link = link(session, user, false);
		return ok(link == null ? new Account(null, false) : new Account(link.name, link.token != null));
	}

	@PostMapping("/connect")
	ApiResponse<String> connect(HttpSession session, Principal user) {
		var result = cloud.data(cloud.request("/index.php/login/v2").POST(noBody()));
		String login = result.path("login").asString("");
		if (!login.startsWith(cloud.origin + "/login/v2/flow/")) throw failed();
		var link = new Link(user.getName());
		link.token = result.path("poll").path("token").asString("");
		if (link.token.isBlank()) throw failed();
		session.setAttribute(KEY, link);
		return ok(login);
	}

	@PostMapping("/confirm")
	ApiResponse<Account> confirm(HttpSession session, Principal user) {
		var link = link(session, user, false);
		if (link == null) throw invalid();
		synchronized (link) {
			if (link.token != null) {
				var result = cloud.data(cloud.request("/login/v2/poll")
						.header("Content-Type", "application/x-www-form-urlencoded")
						.POST(ofString("token=" + form(link.token))));
				String name = result.path("loginName").asString("");
				String pass = result.path("appPassword").asString("");
				if (name.isBlank() || name.contains("/") || name.contains(":") || pass.isBlank()) throw failed();
				link.name = name;
				link.auth = basic(name, pass);
				link.token = null;
			}
			return ok(new Account(link.name, false));
		}
	}

	@PostMapping("/disconnect")
	ApiResponse<Boolean> disconnect(HttpSession session) {
		session.removeAttribute(KEY);
		return ok(true);
	}

	@GetMapping("/recent")
	ApiResponse<List<Cloud.Recent>> recent(HttpSession session, Principal user) {
		var link = link(session, user, true);
		var request = cloud.request("/index.php/apps/files/api/v1/recent/")
				.header("Authorization", link.auth).header("Accept", "application/json").GET();
		return ok(Cloud.recent(cloud.data(request)));
	}

	@GetMapping("/list")
	ApiResponse<List<Entry>> list(HttpSession session, Principal user, @RequestParam(defaultValue = "") String path) {
		var link = link(session, user, true);
		var request = link.dav(path).header("Depth", "1").header("Content-Type", "application/xml")
				.method("PROPFIND", ofString("""
						<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/></d:prop></d:propfind>
						"""));
		return ok(parse(cloud.bytes(request), "/remote.php/dav/files/" + link.name + (path.isEmpty() ? "" : "/" + path)));
	}

	@GetMapping("/download")
	void download(HttpSession session, Principal user, @RequestParam String path, HttpServletResponse response)
			throws IOException {
		if (path.isBlank()) throw invalid();
		var result = cloud.send(link(session, user, true).dav(path).GET());
		try (var stream = result.body()) {
			check(result.statusCode());
			response.setContentType("application/octet-stream");
			response.setHeader("Content-Disposition", ContentDisposition.attachment()
					.filename(path.substring(path.lastIndexOf('/') + 1), UTF_8).build().toString());
			stream.transferTo(response.getOutputStream());
		}
	}

	@PutMapping(value = "/upload", consumes = "application/octet-stream")
	ApiResponse<Boolean> upload(HttpSession session, Principal user, @RequestParam String path,
			HttpServletRequest request) throws IOException {
		long length = request.getContentLengthLong();
		if (length < 0 || path.isBlank()) throw invalid();
		if (length > 100L * 1024 * 1024) throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
		var link = link(session, user, true);
		try (var input = request.getInputStream()) {
			var body = length == 0 ? noBody() : fromPublisher(ofInputStream(() -> input), length);
			cloud.bytes(link.dav(path).header("If-None-Match", "*")
					.header("Content-Type", "application/octet-stream").PUT(body));
		}
		return ok(true);
	}

	@PostMapping("/delete")
	ApiResponse<Boolean> delete(HttpSession session, Principal user, @RequestBody Target target) {
		encode(target.path());
		cloud.bytes(link(session, user, true).dav(target.path()).DELETE());
		return ok(true);
	}

	@PostMapping("/share")
	ApiResponse<String> share(HttpSession session, Principal user, @RequestBody Share share) {
		encode(share.path());
		if (share.password() == null || share.password().length() < 12 || share.password().length() > 128) throw invalid();
		var link = link(session, user, true);
		String params = "shareType=3&permissions=1&path=" + form("/" + share.path())
				+ "&password=" + form(share.password()) + "&expireDate=" + LocalDate.now().plusDays(7);
		var result = cloud.data(cloud.request("/ocs/v2.php/apps/files_sharing/api/v1/shares?format=json")
				.header("Authorization", link.auth).header("Content-Type", "application/x-www-form-urlencoded")
				.POST(ofString(params)));
		String url = result.path("ocs").path("data").path("url").asString("");
		if (!url.startsWith(cloud.origin + "/s/")) throw failed();
		return ok(url);
	}
}
