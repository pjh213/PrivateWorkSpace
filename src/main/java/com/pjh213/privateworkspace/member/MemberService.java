package com.pjh213.privateworkspace.member;

import java.time.OffsetDateTime;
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
	public record Member(UUID id, Status status, OffsetDateTime createdAt, Set<Permission> permissions) {}

	private final JdbcClient db;

	public MemberService(JdbcClient db) {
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
			SELECT m.id, m.status, m.created_at, p.permission
			FROM members m LEFT JOIN member_permissions p ON p.member_id = m.id
			""";

	private static final ResultSetExtractor<List<Member>> READ_MEMBERS = rs -> {
		var users = new LinkedHashMap<UUID, Member>();
		while (rs.next()) {
			UUID id = rs.getObject("id", UUID.class);
			if (!users.containsKey(id)) {
				users.put(id, new Member(id, Status.valueOf(rs.getString("status")),
						rs.getObject("created_at", OffsetDateTime.class), EnumSet.noneOf(Permission.class)));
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

	@Transactional
	public Member changeStatus(UUID id, Status target) {
		if (target == Status.PENDING) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}
		Status current = lock(id);
		if (current != target) {
			db.sql("UPDATE members SET status = ? WHERE id = ?").params(target.name(), id).update();
			replace(id, target == Status.ACTIVE
					? EnumSet.of(Permission.FILE_READ, Permission.FILE_UPLOAD, Permission.FILE_DELETE) : Set.of());
		}
		return find(id);
	}

	@Transactional
	public Member changePermissions(UUID id, Set<Permission> permissions) {
		if (lock(id) != Status.ACTIVE) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		replace(id, permissions);
		return find(id);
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
