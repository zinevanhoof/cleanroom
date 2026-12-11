package com.zinevanhoof.cleanroom.auth;

import java.util.UUID;

/** The signed-in user as Kratos reports it. The identity id is the principal name and the owner id of user data. */
public record KratosIdentity(UUID id, String email, boolean emailVerified) {
}
