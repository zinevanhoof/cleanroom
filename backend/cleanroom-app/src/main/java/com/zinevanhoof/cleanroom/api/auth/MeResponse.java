package com.zinevanhoof.cleanroom.api.auth;

import java.util.List;
import java.util.UUID;

import com.zinevanhoof.cleanroom.auth.KratosIdentity;
import com.zinevanhoof.cleanroom.config.LimitsProperties;

/** The signed-in user and the upload limits that apply to them. */
public record MeResponse(UUID id, String email, boolean emailVerified, Limits limits) {

	public record Limits(long maxFileBytes, List<String> allowedExtensions) {
	}

	public static MeResponse from(KratosIdentity identity, LimitsProperties limits) {
		return new MeResponse(identity.id(), identity.email(), identity.emailVerified(),
				new Limits(limits.maxFileBytes().toBytes(), limits.allowedExtensions()));
	}

}
