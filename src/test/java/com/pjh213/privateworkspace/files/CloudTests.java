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
	@SuppressWarnings("unchecked")
	void thumbnailUsesLinkedAccountAndRejectsNonImagesAndLargeBodies() throws Exception {
		var cloud = spy(new Cloud("https://cloud.example.org", new ObjectMapper()));
		var api = new FileController(cloud, connections, mock(MemberService.class));
		var output = new org.springframework.mock.web.MockHttpServletResponse();
		java.security.Principal user = () -> "viewer";
		connections.add(user.getName(), Connections.Provider.NEXTCLOUD, cloud.origin + "\nalice\nBasic sample");
		for (String path : List.of("../file.jpg", "script.svg", "doc.pdf", "a//b.mp4")) {
			assertThrows(ResponseStatusException.class, () -> api.preview(user, path, output));
		}
		assertThrows(ResponseStatusException.class, () -> api.preview(() -> "other", "file.jpg", output));
		verify(cloud, never()).send(any());
		java.net.http.HttpResponse<java.io.InputStream> response = mock(java.net.http.HttpResponse.class);
		doReturn(response).when(cloud).send(any());
		when(response.statusCode()).thenReturn(200);
		var jpeg = java.net.http.HttpHeaders.of(java.util.Map.of("Content-Type", List.of("image/jpeg")), (k,v) -> true);
		var html = java.net.http.HttpHeaders.of(java.util.Map.of("Content-Type", List.of("text/html")), (k,v) -> true);
		when(response.headers()).thenReturn(jpeg, html, jpeg);
		when(response.body()).thenReturn(new java.io.ByteArrayInputStream(new byte[]{1,2}),
				java.io.InputStream.nullInputStream(), new java.io.ByteArrayInputStream(new byte[524289]));
		api.preview(user, "사진/a &b.MP4", output);
		var request = org.mockito.ArgumentCaptor.forClass(HttpRequest.Builder.class);
		verify(cloud).send(request.capture());
		var sent = request.getValue().build();
		assertEquals("Basic sample", sent.headers().firstValue("Authorization").orElseThrow());
		assertTrue(sent.uri().toString().endsWith("&file=%EC%82%AC%EC%A7%84%2Fa+%26b.MP4"));
		assertEquals("private, no-store", output.getHeader("Cache-Control"));
		assertEquals("image/jpeg", output.getContentType());
		assertArrayEquals(new byte[]{1,2}, output.getContentAsByteArray());
		assertThrows(ResponseStatusException.class, () -> api.preview(user, "bad.jpg", output));
		assertThrows(ResponseStatusException.class, () -> api.preview(user, "large.png", output));
	}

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
				  <d:response><d:href>/files/me/%ED%95%9C%20a.txt</d:href><d:getcontentlength>42</d:getcontentlength><d:getlastmodified>Sun, 01 Jan 2023 00:00:00 GMT</d:getlastmodified></d:response>
				</d:multistatus>
				""";
		assertEquals(List.of(new Cloud.Entry("dir", true, 0, null), new Cloud.Entry("한 a.txt", false, 42, "Sun, 01 Jan 2023 00:00:00 GMT")),
				Cloud.parse(xml.getBytes(UTF_8), "/files/me"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void fileOrganizationStaysWithinAccountAndNeverReplacesDestination() {
		var cloud = spy(new Cloud("https://cloud.example.org", new ObjectMapper()));
		var api = new FileController(cloud, connections, mock(MemberService.class));
		java.security.Principal user = () -> "organizer";
		connections.add(user.getName(), Connections.Provider.NEXTCLOUD, cloud.origin + "\nalice\nBasic sample");
		for (String dest : List.of("", "/x", "../x", "docs", "docs/sub", "x/../y")) {
			assertThrows(ResponseStatusException.class, () -> api.move(user, new FileController.Move("docs", dest)));
		}
		assertThrows(ResponseStatusException.class, () -> api.folder(user, new FileController.Target("")));
		verify(cloud, never()).send(any());
		java.net.http.HttpResponse<java.io.InputStream> response = mock(java.net.http.HttpResponse.class);
		when(response.body()).thenAnswer(i -> java.io.InputStream.nullInputStream());
		when(response.statusCode()).thenReturn(201, 201, 412, 405, 207);
		doReturn(response).when(cloud).send(any());
		api.folder(user, new FileController.Target("한 글"));
		var move = new FileController.Move("file.txt", "한 글/a #.txt");
		api.move(user, move);
		var requests = org.mockito.ArgumentCaptor.forClass(HttpRequest.Builder.class);
		verify(cloud, times(2)).send(requests.capture());
		assertEquals("MKCOL", requests.getAllValues().getFirst().build().method());
		var sent = requests.getValue().build();
		assertEquals("MOVE", sent.method());
		assertEquals("F", sent.headers().firstValue("Overwrite").orElseThrow());
		assertEquals("https://cloud.example.org/remote.php/dav/files/alice/%ED%95%9C%20%EA%B8%80/a%20%23.txt",
				sent.headers().firstValue("Destination").orElseThrow());
		assertEquals(409, assertThrows(ResponseStatusException.class, () -> api.move(user, move)).getStatusCode().value());
		assertEquals(409, assertThrows(ResponseStatusException.class, () ->
				api.folder(user, new FileController.Target("docs"))).getStatusCode().value());
		assertEquals(502, assertThrows(ResponseStatusException.class, () -> api.move(user, move)).getStatusCode().value());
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
