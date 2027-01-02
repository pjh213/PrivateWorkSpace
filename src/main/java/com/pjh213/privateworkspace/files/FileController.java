package com.pjh213.privateworkspace.files;

import com.pjh213.privateworkspace.member.MemberService;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.security.Principal;
import java.time.LocalDate;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import com.pjh213.privateworkspace.connection.Connections;
import static com.pjh213.privateworkspace.connection.Connections.Provider.NEXTCLOUD;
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

	private final Connections connections;

	private final MemberService members;

	FileController(Cloud cloud, Connections connections, MemberService members) {
		this.members = members;
		this.connections = connections;
		this.cloud = cloud;
	}

	record Account(String name, boolean pending, MemberService.Storage storage) {}
	record Setup(String password) {
		@Override public String toString() { return "Setup[redacted]"; }
	}

	@PostMapping("/setup")
	ApiResponse<Boolean> setup(Principal user, @RequestBody Setup setup) {
		var password = setup.password();
		if (password == null || password.isBlank() || password.length() < 14 || password.length() > 128)
			throw invalid();
		members.initialize(user.getName(), password);
		return ok(true);
	}
	record Target(String path) {}
	record Share(String path, String password) {}

	private record Pending(String subject, String token) {}

	private final class Link {
		final String name;
		final String auth;

		Link(String name, String auth) {
			this.name = name;
			this.auth = auth;
		}

		void revoke() {
			try {
				cloud.bytes(cloud.request("/ocs/v2.php/core/apppassword").header("Authorization", auth)
						.timeout(java.time.Duration.ofSeconds(5)).DELETE());
			} catch (ResponseStatusException ignored) {
				// If unreachable, revoke the app password in Nextcloud security settings.
			}
		}

		String davPath(String path) {
			String root = "/remote.php/dav/files/" + encode(name) + "/";
			return root + (path.isEmpty() ? "" : encode(path));
		}

		HttpRequest.Builder dav(String path) {
			return cloud.request(davPath(path)).header("Authorization", auth);
		}
	}

	private Link restore(Connections.Saved saved) {
		String[] fields = saved.value().split("\n", 3);
		if (fields.length != 3 || !cloud.origin.equals(fields[0])) throw failed();
		return new Link(fields[1], fields[2]);
	}

	private Link link(Principal user) {
		var saved = connections.find(user.getName(), NEXTCLOUD);
		if (saved == null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED);
		return restore(saved);
	}

	@GetMapping("/account")
	ApiResponse<Account> account(HttpSession session, Principal user) {
		var saved = connections.find(user.getName(), NEXTCLOUD);
		var pending = (Pending) session.getAttribute(KEY);
		var storage = members.storage(user.getName());
		return ok(saved != null ? new Account(restore(saved).name, false, storage)
				: new Account(null, pending != null && pending.subject.equals(user.getName()), storage));
	}

	@PostMapping("/connect")
	ApiResponse<String> connect(HttpSession session, Principal user) {
		connections.requireKey();
		var storage = members.storage(user.getName());
		if (storage != null && storage.needsPassword()) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (connections.find(user.getName(), NEXTCLOUD) != null) throw new ResponseStatusException(HttpStatus.CONFLICT);
		var result = cloud.data(cloud.request("/index.php/login/v2").POST(noBody()));
		String login = result.path("login").asString("");
		if (!login.startsWith(cloud.origin + "/login/v2/flow/")) throw failed();
		String token = result.path("poll").path("token").asString("");
		if (token.isBlank()) throw failed();
		session.setAttribute(KEY, new Pending(user.getName(), token));
		return ok(login);
	}

	@PostMapping("/confirm")
	ApiResponse<Account> confirm(HttpSession session, Principal user) {
		synchronized (session) {
			var pending = (Pending) session.getAttribute(KEY);
			if (pending == null || !pending.subject.equals(user.getName())) throw invalid();
			var result = cloud.data(cloud.request("/login/v2/poll")
					.header("Content-Type", "application/x-www-form-urlencoded")
					.POST(ofString("token=" + form(pending.token))));
			session.removeAttribute(KEY);
			String name = result.path("loginName").asString("");
			String pass = result.path("appPassword").asString("");
			if (name.isBlank() || name.contains("/") || name.contains(":") || name.contains("\n") || pass.isBlank())
				throw failed();
			var link = new Link(name, basic(name, pass));
			var storage = members.storage(user.getName());
			if (storage != null && (!storage.login().equals(name) || storage.needsPassword())) {
				link.revoke();
				throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
			}
			try {
				connections.add(user.getName(), NEXTCLOUD, cloud.origin + "\n" + name + "\n" + link.auth);
			} catch (RuntimeException ex) {
				link.revoke();
				throw ex;
			}
			return ok(new Account(name, false, storage));
		}
	}

	@PostMapping("/disconnect")
	ApiResponse<Boolean> disconnect(HttpSession session, Principal user) {
		session.removeAttribute(KEY);
		var saved = connections.find(user.getName(), NEXTCLOUD);
		if (saved != null) {
			connections.remove(user.getName(), NEXTCLOUD, saved.revision());
			restore(saved).revoke();
		}
		return ok(true);
	}

	@GetMapping("/recent")
	ApiResponse<List<Cloud.Recent>> recent(HttpSession session, Principal user) {
		var link = link(user);
		var request = cloud.request("/index.php/apps/files/api/v1/recent/")
				.header("Authorization", link.auth).header("Accept", "application/json").GET();
		return ok(Cloud.recent(cloud.data(request)));
	}

	@GetMapping("/list")
	ApiResponse<List<Entry>> list(HttpSession session, Principal user, @RequestParam(defaultValue = "") String path) {
		var link = link(user);
		var request = link.dav(path).header("Depth", "1").header("Content-Type", "application/xml")
				.method("PROPFIND", ofString("""
						<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop></d:propfind>
						"""));
		return ok(parse(cloud.bytes(request), "/remote.php/dav/files/" + link.name + (path.isEmpty() ? "" : "/" + path)));
	}

	@GetMapping("/preview")
	void preview(Principal user, @RequestParam String path, HttpServletResponse response) throws IOException {
		encode(path); // Apply the same path validation as a DAV download before query encoding.
		if (!path.toLowerCase(java.util.Locale.ROOT).matches(".*[.](jpe?g|png|gif|webp|bmp|heic|heif|avif|mp4|m4v|mov|webm|mkv|avi|3gp)"))
			throw invalid();
		var link = link(user);
		var request = cloud.request("/index.php/core/preview.png?x=128&y=128&forceIcon=0&file=" + form(path))
				.header("Authorization", link.auth).GET();
		var preview = cloud.send(request);
		try (var stream = preview.body()) {
			check(preview.statusCode());
			var type = preview.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].strip();
			if (!List.of("image/jpeg", "image/png", "image/webp", "image/gif").contains(type)) throw failed();
			int limit = 512 * 1024;
			byte[] data = stream.readNBytes(limit + 1);
			if (data.length == 0 || data.length > limit) throw failed();
			response.setHeader("Cache-Control", "private, no-store");
			response.setHeader("X-Content-Type-Options", "nosniff");
			response.setContentType(type);
			response.getOutputStream().write(data);
		}
	}

	@GetMapping("/download")
	void download(HttpSession session, Principal user, @RequestParam String path, HttpServletResponse response)
			throws IOException {
		if (path.isBlank()) throw invalid();
		var result = cloud.send(link(user).dav(path).GET());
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
		var link = link(user);
		try (var input = request.getInputStream()) {
			var body = length == 0 ? noBody() : fromPublisher(ofInputStream(() -> input), length);
			cloud.bytes(link.dav(path).header("If-None-Match", "*")
					.header("Content-Type", "application/octet-stream").PUT(body));
		}
		return ok(true);
	}

	record Move(String path, String destination) {}

	@PostMapping("/folder")
	ApiResponse<Boolean> folder(Principal user, @RequestBody Target target) {
		encode(target.path());
		var request = link(user).dav(target.path()).method("MKCOL", noBody());
		writeDav(request);
		return ok(true);
	}

	@PostMapping("/move")
	ApiResponse<Boolean> move(Principal user, @RequestBody Move move) {
		encode(move.path());
		encode(move.destination());
		if (move.destination().equals(move.path()) || move.destination().startsWith(move.path() + "/"))
			throw invalid();
		var account = link(user);
		var request = account.dav(move.path()).method("MOVE", noBody())
				.header("Destination", cloud.origin + account.davPath(move.destination()))
				.header("Overwrite", "F");
		writeDav(request);
		return ok(true);
	}

	private void writeDav(HttpRequest.Builder request) {
		var response = cloud.send(request);
		try (var body = response.body()) {
			int status = response.statusCode();
			if (status == 405 || status == 412) throw new ResponseStatusException(HttpStatus.CONFLICT);
			check(status);
			// Multi-status may contain per-resource errors.
			if (status != 201 && status != 204) throw failed();
		} catch (IOException ex) {
			throw failed();
		}
	}

	@PostMapping("/delete")
	ApiResponse<Boolean> delete(HttpSession session, Principal user, @RequestBody Target target) {
		encode(target.path());
		cloud.bytes(link(user).dav(target.path()).DELETE());
		return ok(true);
	}

	@PostMapping("/share")
	ApiResponse<String> share(HttpSession session, Principal user, @RequestBody Share share) {
		encode(share.path());
		if (share.password() == null || share.password().length() < 12 || share.password().length() > 128) throw invalid();
		var link = link(user);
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
