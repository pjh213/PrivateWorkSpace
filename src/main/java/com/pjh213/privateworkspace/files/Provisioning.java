package com.pjh213.privateworkspace.files;

import java.net.http.HttpRequest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

import static com.pjh213.privateworkspace.files.Cloud.*;

@Service
public class Provisioning {
	private final Cloud cloud;
	private final String authorization;
	private final String group;
	private final SecureRandom random = new SecureRandom();

	public Provisioning(Cloud cloud, @Value("${NC_MANAGER_USER:}") String user,
			@Value("${NC_MANAGER_PASSWORD:}") String password,
			@Value("${NC_MEMBER_GROUP:pws-members}") String group) {
		this.cloud = cloud;
		this.group = group;
		authorization = user.isBlank() || password.isBlank() ? null : basic(user, password);
	}

	private JsonNode call(String method, String suffix, String fields) {
		if (authorization == null || group.isBlank() || "admin".equalsIgnoreCase(group))
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		var request = cloud.request("/ocs/v2.php/cloud/users" + suffix + "?format=json")
				.timeout(Duration.ofSeconds(12)).header("Authorization", authorization)
				.header("Content-Type", "application/x-www-form-urlencoded")
				.method(method, fields.isEmpty() ? HttpRequest.BodyPublishers.noBody()
						: HttpRequest.BodyPublishers.ofString(fields));
		JsonNode ocs;
		try {
			ocs = cloud.data(request).path("ocs");
		} catch (ResponseStatusException ex) {
			if ("GET".equals(method) && ex.getStatusCode().value() == 404) return null;
			throw failed();
		}
		if (!"ok".equals(ocs.path("meta").path("status").asString(""))) throw failed();
		return ocs.path("data");
	}

	private String path(String id) {
		if (!id.matches("pws-[a-f0-9]{32}|[a-z][a-z0-9_-]{2,31}")) throw failed();
		return "/" + id;
	}

	private boolean exists(String id) {
		var data = call("GET", path(id) + "/groups", "");
		if (data == null) return false;
		var groups = data.path("groups");
		if (groups.size() != 1 || !group.equals(groups.path(0).asString(""))) throw failed();
		return true;
	}

	// Never claim an existing account based on an administrator-entered login.
	public void create(String id, int quotaGb) {
		if (exists(id)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		byte[] bytes = new byte[32];
		random.nextBytes(bytes);
		String initial = "Pa7!" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		var created = call("POST", "", "userid=" + id + "&password=" + form(initial)
				+ "&groups%5B%5D=" + form(group) + "&quota=" + form(quotaGb + " GB"));
		if (!id.equals(created.path("id").asString(""))) throw failed();
	}

	public void displayName(String id, String name) {
		if (!exists(id)) throw failed();
		call("PUT", path(id), "key=displayname&value=" + form(name));
	}

	public void provision(String id, int quotaGb) {
		if (id.matches("pws-[a-f0-9]{32}") && !exists(id)) create(id, quotaGb);
		// Reconcile a partial creation on retry using the reserved, random account ID.
		quota(id, quotaGb);
	}

	public void quota(String id, int gb) {
		if (!exists(id)) throw failed();
		call("PUT", path(id), "key=quota&value=" + form(gb + " GB"));
	}

	public void enable(String id, boolean enabled) {
		if (!exists(id)) throw failed();
		call("PUT", path(id) + (enabled ? "/enable" : "/disable"), "");
	}

	public void password(String id, String password) {
		if (!exists(id)) throw failed();
		call("PUT", path(id), "key=password&value=" + form(password));
	}
}
