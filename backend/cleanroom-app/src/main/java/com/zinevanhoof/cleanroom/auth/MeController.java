package com.zinevanhoof.cleanroom.auth;

import com.zinevanhoof.cleanroom.api.auth.MeResponse;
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
	MeResponse me(@AuthenticationPrincipal KratosIdentity identity) {
		return MeResponse.from(identity, limits);
	}

}
