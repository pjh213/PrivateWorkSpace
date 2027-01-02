package com.pjh213.privateworkspace.member;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.pjh213.privateworkspace.global.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/users")
class MemberController {

	private final MemberService members;

	MemberController(MemberService members) {
		this.members = members;
	}

	private static final String DISPLAY = "[^\\p{C}\\p{Z}][^\\p{C}\\p{Zl}\\p{Zp}]{0,59}";

	record StatusUpdate(@NotNull MemberService.Status status, @Min(1) @Max(10240) Integer quotaGb,
			@Pattern(regexp = "[a-z][a-z0-9_-]{2,31}") String cloudId,
			@Pattern(regexp = DISPLAY) String displayName) {}
	record PermissionUpdate(@NotNull Set<@NotNull Permission> permissions, @Min(1) @Max(10240) Integer quotaGb,
			@Pattern(regexp = DISPLAY) String displayName) {}

	@GetMapping
	ApiResponse<List<MemberService.Member>> list() {
		return ApiResponse.ok(members.list());
	}

	@PutMapping("/{id}/status")
	ApiResponse<MemberService.Member> status(@PathVariable UUID id, @Valid @RequestBody StatusUpdate update) {
		if (update.status() == MemberService.Status.ACTIVE) members.reserve(id, update.cloudId(), update.quotaGb());
		return ApiResponse.ok(members.changeStatus(id, update.status(), update.quotaGb(), update.displayName()));
	}

	@PutMapping("/{id}/permissions")
	ApiResponse<MemberService.Member> permissions(@PathVariable UUID id, @Valid @RequestBody PermissionUpdate update) {
		return ApiResponse.ok(members.changePermissions(id, update.permissions(), update.quotaGb(), update.displayName()));
	}
}
