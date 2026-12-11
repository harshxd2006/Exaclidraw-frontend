package com.harsh.exacollab.security;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.security.Principal;
import java.util.UUID;

public final class SecurityUtils {

    private SecurityUtils() {
    }

    public static AuthenticatedUserPrincipal requireUser(Principal principal) {
        if (principal instanceof AuthenticatedUserPrincipal userPrincipal) {
            return userPrincipal;
        }
        if (principal instanceof Authentication auth) {
            Object authPrincipal = auth.getPrincipal();
            if (authPrincipal instanceof AuthenticatedUserPrincipal userPrincipal) {
                return userPrincipal;
            }
            if (auth instanceof JwtAuthenticationToken jwtAuth) {
                Jwt jwt = jwtAuth.getToken();
                UUID userId = UUID.fromString(jwt.getSubject());
                String username = jwt.getClaimAsString("username");
                if (username == null || username.isBlank()) {
                    throw new AccessDeniedException("Missing username claim");
                }
                return new AuthenticatedUserPrincipal(userId, username);
            }
        }
        throw new AccessDeniedException("Authentication required");
    }
}

