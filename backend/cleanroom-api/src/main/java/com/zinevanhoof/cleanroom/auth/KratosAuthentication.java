package com.zinevanhoof.cleanroom.auth;

import java.util.List;

import org.springframework.security.authentication.AbstractAuthenticationToken;

/** An authenticated Kratos session. {@link #getName()} is the Kratos identity id. */
public class KratosAuthentication extends AbstractAuthenticationToken {

	private final KratosIdentity identity;

	public KratosAuthentication(KratosIdentity identity) {
		super(List.of());
		this.identity = identity;
		setAuthenticated(true);
	}

	@Override
	public KratosIdentity getPrincipal() {
		return identity;
	}

	@Override
	public Object getCredentials() {
		return null;
	}

	@Override
	public String getName() {
		return identity.id().toString();
	}

}
