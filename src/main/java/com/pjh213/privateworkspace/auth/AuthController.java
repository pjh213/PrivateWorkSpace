package com.pjh213.privateworkspace.auth;

import com.pjh213.privateworkspace.global.ApiResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
class AuthController {

	@GetMapping("/me")
	ApiResponse<String> me() {
		return ApiResponse.ok("OWNER");
	}

	record Token(String headerName, String token) {}

	@GetMapping("/csrf")
	ApiResponse<Token> csrf(CsrfToken csrf) {
		return ApiResponse.ok(new Token(csrf.getHeaderName(), csrf.getToken()));
	}
}
