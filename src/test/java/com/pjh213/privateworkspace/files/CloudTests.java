package com.pjh213.privateworkspace.files;

import com.pjh213.privateworkspace.connection.Connections;
import com.pjh213.privateworkspace.member.MemberService;
import java.util.List;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.ObjectMapper;
import java.net.http.HttpRequest;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static java.nio.charset.StandardCharsets.UTF_8;

@org.springframework.boot.test.context.SpringBootTest
@org.springframework.transaction.annotation.Transactional
class CloudTests {
	@org.springframework.beans.factory.annotation.Autowired Connections connections;
	@Test
	void rejectsUnsafePathsAndEncodesNamesOnce() {
		for (String path : List.of("", ".", "..", "/root", "a/../b", "a//b", "x\\y", "name\n")) {
			assertThrows(ResponseStatusException.class, () -> Cloud.encode(path));
		}
		assertEquals("a%20b/%23%25%3F.txt", Cloud.encode("a b/#%?.txt"));
	}

	@Test
	void davReturnsOnlyDirectChildrenAndDecodesKoreanNames() {
		String xml = """
				<d:multistatus xmlns:d="DAV:">
				  <d:response><d:href>/files/me/</d:href></d:response>
				  <d:response><d:href>/files/me/dir/</d:href><d:collection/></d:response>
				  <d:response><d:href>/files/me/dir/nested</d:href></d:response>
				  <d:response><d:href>/files/other/private</d:href></d:response>
				  <d:response><d:href>/files/me/%ED%95%9C%20a.txt</d:href><d:getcontentlength>42</d:getcontentlength></d:response>
				</d:multistatus>
				""";
		assertEquals(List.of(new Cloud.Entry("dir", true, 0), new Cloud.Entry("한 a.txt", false, 42)),
				Cloud.parse(xml.getBytes(UTF_8), "/files/me"));
	}

	@Test
	void rejectsDoctypeAndMapsExpiredCredential() {
		assertThrows(ResponseStatusException.class, () ->
				Cloud.parse("<!DOCTYPE x><x/>".getBytes(UTF_8), "/"));
		assertEquals(428, assertThrows(ResponseStatusException.class, () -> Cloud.check(401)).getStatusCode().value());
	}

	@Test
	void rejectsDifferentAccountAndRevokesUnexpectedGrant() {
		var session = new MockHttpSession();
		var members = mock(MemberService.class);
		when(members.storage("member")).thenReturn(new MemberService.Storage("assigned", 5, false, null));
		var json = new ObjectMapper();
		var cloud = spy(new Cloud("https://cloud.example.org", json));
		doReturn(json.readTree("""
				{"login":"https://cloud.example.org/login/v2/flow/code","poll":{"token":"hidden"}}
				"""), json.readTree("""
				{"loginName":"other","appPassword":"test-only"}
				""")).when(cloud).data(any());
		doReturn(new byte[0]).when(cloud).bytes(any());
		var controller = new FileController(cloud, connections, members);
		controller.connect(session, () -> "member");
		assertEquals(422, assertThrows(ResponseStatusException.class,
				() -> controller.confirm(session, () -> "member")).getStatusCode().value());
		assertNull(connections.find("member", Connections.Provider.NEXTCLOUD));
		verify(cloud).bytes(argThat(req -> req.build().method().equals("DELETE")));
	}

	@Test
	void credentialsSurviveLogoutUntilExplicitDisconnect() throws Exception {
		var session = new MockHttpSession();
		var json = new ObjectMapper();
		var cloud = spy(new Cloud("https://cloud.example.org", json));
		doReturn(json.readTree("""
				{"login":"https://cloud.example.org/login/v2/flow/code","poll":{"token":"hidden"}}
				"""), json.readTree("""
				{"loginName":"alice","appPassword":"test-only"}
				""")).when(cloud).data(any());
		doReturn(new byte[0]).when(cloud).bytes(any());
		var controller = new FileController(cloud, connections, mock(MemberService.class));
		var login = controller.connect(session, () -> "subject");
		assertEquals("https://cloud.example.org/login/v2/flow/code", login.data());
		var account = controller.confirm(session, () -> "subject");
		assertEquals("alice", account.data().name());
		assertFalse(json.writeValueAsString(account).contains("test-only"));
		assertNull(controller.account(new MockHttpSession(), () -> "other").data().name());
		var req = new MockHttpServletRequest();
		req.setContent(new byte[]{1,2});
		controller.upload(session, () -> "subject", "a b.txt", req);
		var captor = org.mockito.ArgumentCaptor.forClass(HttpRequest.Builder.class);
		session.invalidate();
		verify(cloud, times(1)).bytes(any());
		var next = new MockHttpSession();
		assertEquals("alice", controller.account(next, () -> "subject").data().name());
		controller.disconnect(next, () -> "subject");
		assertNull(controller.account(next, () -> "subject").data().name());
		verify(cloud, times(2)).bytes(captor.capture());
		var upload = captor.getAllValues().getFirst().build();
		assertEquals("/remote.php/dav/files/alice/a%20b.txt", upload.uri().getRawPath());
		assertEquals("*", upload.headers().firstValue("If-None-Match").orElseThrow());
		assertEquals("DELETE", captor.getValue().build().method());
		assertEquals("/ocs/v2.php/core/apppassword", captor.getValue().build().uri().getPath());
	}

	@Test
	void recentFilesExcludeDirectoriesAndUnsafePathsAndSortByModification() {
		var json = new ObjectMapper().readTree("""
				{"files":[
				  {"name":"a","path":"/","type":"file","mtime":1},
				  {"name":"폴더","path":"/","type":"dir","mtime":9},
				  {"name":"secret","path":"/..","type":"file","mtime":10},
				  {"name":"b","path":"/","type":"file","mtime":2},
				  {"name":"사진 #1.jpg","path":"/여행","type":"file","mtime":4},
				  {"name":"c","path":"/","type":"file","mtime":3}
				]}
				""");
		assertEquals(List.of("여행/사진 #1.jpg","c","b"),
				Cloud.recent(json).stream().map(Cloud.Recent::path).toList());
		assertThrows(ResponseStatusException.class, () -> Cloud.recent(json.path("files")));
	}
}
