package com.pjh213.privateworkspace.member;

import java.time.OffsetDateTime;
import com.pjh213.privateworkspace.files.Provisioning;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class MemberService {

	public enum Status { PENDING, ACTIVE, BLOCKED }
	public record Member(UUID id, Status status, OffsetDateTime createdAt, Set<Permission> permissions,
			Integer quotaGb, boolean disablePending, String cloudId, String displayName) {}
	public record Storage(String login, Integer quotaGb, boolean needsPassword, String displayName) {}

	private final JdbcClient db;

	private final Provisioning cloud;

	public MemberService(JdbcClient db, Provisioning cloud) {
		this.cloud = cloud;
		this.db = db;
	}

	@Transactional
	public Member register(String subject) {
		db.sql("INSERT INTO members (id, google_sub, status) VALUES (?, ?, 'PENDING') ON CONFLICT DO NOTHING")
				.params(UUID.randomUUID(), subject).update();
		return db.sql(SELECT_MEMBERS + " WHERE m.google_sub = ?").param(subject).query(READ_MEMBERS).getFirst();
	}

	public boolean allows(String subject, Permission permission) {
		var query = permission == null
				? db.sql("SELECT count(*) FROM members WHERE google_sub = ? AND status = 'ACTIVE'").param(subject)
				: db.sql("""
						SELECT count(*) FROM members m JOIN member_permissions p ON p.member_id = m.id
						WHERE m.google_sub = ? AND m.status = 'ACTIVE' AND p.permission = ?
						""").params(subject, permission.name());
		return query.query(Integer.class).single() == 1;
	}

	public Set<Permission> permissions(String subject) {
		return db.sql(SELECT_MEMBERS + " WHERE m.google_sub = ? AND m.status = 'ACTIVE'")
				.param(subject).query(READ_MEMBERS).stream().findFirst()
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN)).permissions();
	}

	private static final String SELECT_MEMBERS = """
			SELECT m.id, m.status, m.created_at, m.quota_gb, m.disable_pending, m.cloud_id, m.display_name, p.permission
			FROM members m LEFT JOIN member_permissions p ON p.member_id = m.id
			""";

	private static final ResultSetExtractor<List<Member>> READ_MEMBERS = rs -> {
		var users = new LinkedHashMap<UUID, Member>();
		while (rs.next()) {
			UUID id = rs.getObject("id", UUID.class);
			if (!users.containsKey(id)) {
				users.put(id, new Member(id, Status.valueOf(rs.getString("status")),
						rs.getObject("created_at", OffsetDateTime.class), EnumSet.noneOf(Permission.class),
						rs.getObject("quota_gb", Integer.class), rs.getBoolean("disable_pending"),
						rs.getString("cloud_id"), rs.getString("display_name")));
			}
			String permission = rs.getString("permission");
			if (permission != null) {
				users.get(id).permissions().add(Permission.valueOf(permission));
			}
		}
		return List.copyOf(users.values());
	};

	List<Member> list() {
		return db.sql(SELECT_MEMBERS + " ORDER BY m.created_at, m.id").query(READ_MEMBERS);
	}

	private Member find(UUID id) {
		return db.sql(SELECT_MEMBERS + " WHERE m.id = ?").param(id).query(READ_MEMBERS).getFirst();
	}

	// Commit the account mapping before applying quota and permissions. Retrying uses the same ID.
	@Transactional
	public void reserve(UUID id, String requested, Integer quota) {
		var current = lock(id);
		String existing = find(id).cloudId;
		if (current == Status.ACTIVE && existing == null) {
			if (requested != null) throw new ResponseStatusException(HttpStatus.CONFLICT);
			return;
		}
		if (existing != null) {
			if (requested != null && !existing.equals(requested)) throw new ResponseStatusException(HttpStatus.CONFLICT);
			return;
		}
		String login = requested == null ? "pws-" + UUID.randomUUID().toString().replace("-", "") : requested;
		try {
			db.sql("UPDATE members SET cloud_id=? WHERE id=?").params(login, id).update();
		} catch (org.springframework.dao.DuplicateKeyException ex) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		if (requested != null) cloud.create(login, quota == null ? 5 : quota);
	}

	private void rename(Member member, String displayName) {
		if (displayName == null || displayName.equals(member.displayName)) return;
		if (member.cloudId != null) cloud.displayName(member.cloudId, displayName);
		db.sql("UPDATE members SET display_name=? WHERE id=?").params(displayName, member.id).update();
	}

	private String login(UUID id) {
		return db.sql("SELECT cloud_id FROM members WHERE id=?").param(id).query(String.class).single();
	}

	@Transactional
	public Member changeStatus(UUID id, Status target, Integer quota, String displayName) {
		if (target == Status.PENDING) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		var current = lock(id);
		var member = find(id);
		if (target == Status.ACTIVE) {
			if (current == target) return member;
			int gb = quota != null ? quota : member.quotaGb == null ? 5 : member.quotaGb;
			String name = login(id);
			if (member.quotaGb == null) cloud.provision(name, gb);
			else cloud.quota(name, gb);
			rename(member, displayName);
			if (member.quotaGb != null) cloud.enable(name, true);
			db.sql("UPDATE members SET status='ACTIVE', quota_gb=?, disable_pending=FALSE WHERE id=?")
					.params(gb, id).update();
			replace(id, EnumSet.of(Permission.FILE_READ, Permission.FILE_UPLOAD, Permission.FILE_DELETE, Permission.CALENDAR));
		} else {
			boolean pending = false;
			if (member.quotaGb != null) {
				try {
					cloud.enable(login(id), false);
				} catch (ResponseStatusException ex) {
					// Local blocking must still succeed during a Nextcloud outage.
					pending = true;
				}
			}
			db.sql("UPDATE members SET status='BLOCKED', disable_pending=? WHERE id=?").params(pending, id).update();
			replace(id, Set.of());
		}
		return find(id);
	}

	@Transactional
	public Member changePermissions(UUID id, Set<Permission> permissions, Integer quota, String displayName) {
		if (lock(id) != Status.ACTIVE) throw new ResponseStatusException(HttpStatus.CONFLICT);
		var member = find(id);
		if (quota != null && !quota.equals(member.quotaGb)) {
			if (member.quotaGb == null) throw new ResponseStatusException(HttpStatus.CONFLICT);
			cloud.quota(login(id), quota);
			db.sql("UPDATE members SET quota_gb=? WHERE id=?").params(quota, id).update();
		}
		rename(member, displayName);
		replace(id, permissions);
		return find(id);
	}

	public Storage storage(String subject) {
		return db.sql("SELECT cloud_id,quota_gb,password_ready,display_name FROM members WHERE google_sub=? AND status='ACTIVE' AND quota_gb IS NOT NULL")
				.param(subject).query((rs, i) -> new Storage(rs.getString(1), rs.getInt(2), !rs.getBoolean(3), rs.getString(4)))
				.optional().orElse(null);
	}

	@Transactional
	public void initialize(String subject, String password) {
		String name = db.sql("""
				SELECT cloud_id FROM members WHERE google_sub=? AND status='ACTIVE' AND quota_gb IS NOT NULL
				AND password_ready=FALSE FOR UPDATE
				""").param(subject).query(String.class).optional()
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
		if (permissions(subject).stream().noneMatch(p -> p.name().startsWith("FILE_")))
			throw new ResponseStatusException(HttpStatus.FORBIDDEN);
		cloud.password(name, password);
		db.sql("UPDATE members SET password_ready=TRUE WHERE cloud_id=?").param(name).update();
	}

	private Status lock(UUID id) {
		return db.sql("SELECT status FROM members WHERE id = ? FOR UPDATE").param(id).query(String.class)
				.optional().map(Status::valueOf).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
	}

	private void replace(UUID id, Set<Permission> permissions) {
		db.sql("DELETE FROM member_permissions WHERE member_id = ?").param(id).update();
		for (Permission permission : permissions) {
			db.sql("INSERT INTO member_permissions (member_id, permission) VALUES (?, ?)")
					.params(id, permission.name()).update();
		}
	}
}
