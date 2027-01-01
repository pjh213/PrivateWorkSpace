package com.pjh213.privateworkspace.auth;

import java.util.List;
import java.util.UUID;

import com.pjh213.privateworkspace.member.MemberService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;

@Service
class GoogleOwnerService implements OAuth2UserService<OidcUserRequest, OidcUser> {

	private final String ownerSub;
	private final MemberService members;

	GoogleOwnerService(@Value("${GOOGLE_OWNER_SUB:}") String ownerSub, MemberService members) {
		this.members = members;
		this.ownerSub = ownerSub.trim();
	}

	@Override
	public OidcUser loadUser(OidcUserRequest request) {
		// Spring Security has already validated the Google ID token at this point.
		var token = request.getIdToken();
		String subject = token.getSubject();
		if (!"google".equals(request.getClientRegistration().getRegistrationId())
				|| subject == null || subject.isBlank()) {
			throw new OAuth2AuthenticationException("invalid_identity");
		}
		if (ownerSub.isEmpty()) {
			throw new OwnerNotConfigured(subject);
		}
		if (ownerSub.equals(subject)) {
			return new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_OWNER")), token);
		}
		var member = members.register(subject);
		return switch (member.status()) {
			case ACTIVE -> new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_MEMBER")), token);
			case PENDING -> throw new Pending(member.id());
			case BLOCKED -> throw new OAuth2AuthenticationException("access_denied");
		};
	}

	static final class Pending extends OAuth2AuthenticationException {
		final UUID id;

		Pending(UUID id) {
			super("approval_pending");
			this.id = id;
		}
	}

	static final class OwnerNotConfigured extends OAuth2AuthenticationException {
		final String subject;

		OwnerNotConfigured(String subject) {
			super("owner_not_configured");
			this.subject = subject;
		}
	}
}
