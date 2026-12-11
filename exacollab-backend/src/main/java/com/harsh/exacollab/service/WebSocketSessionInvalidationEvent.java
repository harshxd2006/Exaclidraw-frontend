package com.harsh.exacollab.service;

import java.util.UUID;

public record WebSocketSessionInvalidationEvent(
        Scope scope,
        UUID userId,
        String tokenJti,
        long minimumTokenVersion,
        String reason) {

    public enum Scope {
        TOKEN_JTI,
        USER_ACCOUNT,
        USER_TOKEN_VERSION
    }

    public static WebSocketSessionInvalidationEvent forTokenJti(UUID userId, String tokenJti, String reason) {
        return new WebSocketSessionInvalidationEvent(Scope.TOKEN_JTI, userId, tokenJti, 0L, reason);
    }

    public static WebSocketSessionInvalidationEvent forUser(UUID userId, String reason) {
        return new WebSocketSessionInvalidationEvent(Scope.USER_ACCOUNT, userId, null, 0L, reason);
    }

    public static WebSocketSessionInvalidationEvent forUserBeforeVersion(
            UUID userId,
            long minimumTokenVersion,
            String reason) {
        return new WebSocketSessionInvalidationEvent(
                Scope.USER_TOKEN_VERSION,
                userId,
                null,
                Math.max(0L, minimumTokenVersion),
                reason
        );
    }
}

