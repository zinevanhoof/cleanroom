package com.zinevanhoof.cleanroom.auth;

import java.util.List;
import java.util.UUID;

import com.zinevanhoof.cleanroom.config.LimitsProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/me")
@RequiredArgsConstructor
class MeController {

	private final LimitsProperties limits;

	@GetMapping
	Me me(@AuthenticationPrincipal KratosIdentity identity) {
		return new Me(identity.id(), identity.email(), identity.emailVerified(),
				new Limits(limits.maxFileBytes().toBytes(), limits.allowedExtensions()));
	}

	record Me(UUID id, String email, boolean emailVerified, Limits limits) {
	}

	record Limits(long maxFileBytes, List<String> allowedExtensions) {
	}

}
