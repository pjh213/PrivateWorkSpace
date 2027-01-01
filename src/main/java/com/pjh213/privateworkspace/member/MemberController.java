package com.pjh213.privateworkspace.member;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.pjh213.privateworkspace.global.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/users")
class MemberController {

	private final MemberService members;

	MemberController(MemberService members) {
		this.members = members;
	}

	record StatusUpdate(@NotNull MemberService.Status status) {}
	record PermissionUpdate(@NotNull Set<@NotNull Permission> permissions) {}

	@GetMapping
	ApiResponse<List<MemberService.Member>> list() {
		return ApiResponse.ok(members.list());
	}

	@PutMapping("/{id}/status")
	ApiResponse<MemberService.Member> status(@PathVariable UUID id, @Valid @RequestBody StatusUpdate update) {
		return ApiResponse.ok(members.changeStatus(id, update.status()));
	}

	@PutMapping("/{id}/permissions")
	ApiResponse<MemberService.Member> permissions(@PathVariable UUID id, @Valid @RequestBody PermissionUpdate update) {
		return ApiResponse.ok(members.changePermissions(id, update.permissions()));
	}
}
