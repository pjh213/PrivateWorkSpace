package com.pjh213.privateworkspace;

import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.pjh213.privateworkspace.connection.Connections;
import static com.pjh213.privateworkspace.connection.Connections.Provider.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class ConnectionsTests {
	@Autowired Connections store;
	@Autowired JdbcClient db;

	@Test
	void rejectsCopiedCiphertextAndWrongKey() {
		store.add("one", CALENDAR, "sensitive");
		assertNull(store.find("one", NEXTCLOUD));
		assertEquals("sensitive", store.find("one", CALENDAR).value());
		var other = new Connections(db, Base64.getEncoder().encodeToString(new byte[32]));
		assertThrows(ResponseStatusException.class, () -> other.find("one", CALENDAR));
		db.sql("UPDATE service_connections SET google_sub='two' WHERE google_sub='one'").update();
		assertThrows(ResponseStatusException.class, () -> store.find("two", CALENDAR));
		assertThrows(ResponseStatusException.class, () -> new Connections(db, "").add("a", CALENDAR, "test"));
	}
}
