package com.pjh213.privateworkspace.auth;

import java.util.EnumSet;
import java.util.Set;

import com.pjh213.privateworkspace.global.ApiResponse;
import com.pjh213.privateworkspace.member.MemberService;
import com.pjh213.privateworkspace.member.Permission;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
class AuthController {

	private final MemberService members;

	AuthController(MemberService members) {
		this.members = members;
	}

	@GetMapping("/me")
	ApiResponse<String> me(HttpServletRequest request) {
		return ApiResponse.ok(request.isUserInRole("OWNER") ? "OWNER" : "MEMBER");
	}

	@GetMapping("/permissions")
	ApiResponse<Set<Permission>> permissions(HttpServletRequest request, Authentication user) {
		return ApiResponse.ok(request.isUserInRole("OWNER")
				? EnumSet.allOf(Permission.class) : members.permissions(user.getName()));
	}

	record Token(String headerName, String token) {}

	@GetMapping("/csrf")
	ApiResponse<Token> csrf(CsrfToken csrf) {
		return ApiResponse.ok(new Token(csrf.getHeaderName(), csrf.getToken()));
	}
}
