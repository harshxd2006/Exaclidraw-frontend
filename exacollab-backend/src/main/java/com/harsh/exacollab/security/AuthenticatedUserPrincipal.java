package com.harsh.exacollab.security;

import java.security.Principal;
import java.util.UUID;

public record AuthenticatedUserPrincipal(
        UUID userId,
        String username,
        String tokenJti,
        long tokenVersion) implements Principal {

    public AuthenticatedUserPrincipal(UUID userId, String username) {
        this(userId, username, null, 0L);
    }

    @Override
    public String getName() {
        return username;
    }
}
