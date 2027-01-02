package com.pjh213.privateworkspace.connection;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static java.nio.charset.StandardCharsets.UTF_8;

@Service
public class Connections {
	public enum Provider { CALENDAR, NEXTCLOUD }
	public record Saved(UUID revision, String value) {
		@Override public String toString() { return "Saved[redacted]"; }
	}

	private final JdbcClient db;
	private final SecureRandom random = new SecureRandom();
	private final SecretKeySpec key;

	public Connections(JdbcClient db, @Value("${PWS_CONNECTION_KEY:}") String encoded) {
		this.db = db;
		byte[] bytes = Base64.getDecoder().decode(encoded);
		if (bytes.length != 0 && bytes.length != 32) throw new IllegalStateException("Invalid connection key");
		key = bytes.length == 0 ? null : new SecretKeySpec(bytes, "AES");
	}

	public void requireKey() {
		if (key == null) throw unavailable();
	}

	private ResponseStatusException unavailable() {
		return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
	}

	private byte[] crypt(int mode, String subject, Provider provider, UUID revision, byte[] data) {
		requireKey();
		byte[] nonce = new byte[12];
		boolean encrypt = mode == Cipher.ENCRYPT_MODE;
		if (encrypt) random.nextBytes(nonce);
		else if (data.length >= 28) System.arraycopy(data, 0, nonce, 0, nonce.length);
		else throw unavailable();
		try {
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(mode, key, new GCMParameterSpec(128, nonce));
			cipher.updateAAD((provider + ":" + revision + ":" + subject).getBytes(UTF_8));
			if (!encrypt) return cipher.doFinal(data, nonce.length, data.length - nonce.length);
			byte[] result = cipher.doFinal(data);
			return ByteBuffer.allocate(nonce.length + result.length).put(nonce).put(result).array();
		} catch (GeneralSecurityException ex) {
			throw unavailable();
		}
	}

	public Saved find(String subject, Provider provider) {
		return db.sql("SELECT revision, encrypted FROM service_connections WHERE google_sub=? AND provider=?")
				.params(subject, provider.name()).query((rs, i) -> {
					var revision = rs.getObject(1, UUID.class);
					return new Saved(revision, new String(crypt(Cipher.DECRYPT_MODE, subject, provider,
							revision, rs.getBytes(2)), UTF_8));
				}).optional().orElse(null);
	}

	public UUID add(String subject, Provider provider, String value) {
		var revision = UUID.randomUUID();
		byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, subject, provider, revision, value.getBytes(UTF_8));
		try {
			db.sql("INSERT INTO service_connections (google_sub, provider, revision, encrypted) VALUES (?, ?, ?, ?)")
					.params(subject, provider.name(), revision, encrypted).update();
		} catch (org.springframework.dao.DuplicateKeyException ex) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return revision;
	}

	public void remove(String subject, Provider provider, UUID revision) {
		db.sql("DELETE FROM service_connections WHERE google_sub=? AND provider=? AND revision=?")
				.params(subject, provider.name(), revision).update();
	}
}
