package com.harsh.exacollab.security;

import java.security.Principal;
import java.util.UUID;

public record AuthenticatedUserPrincipal(UUID userId, String username) implements Principal {

    @Override
    public String getName() {
        return username;
    }
}

