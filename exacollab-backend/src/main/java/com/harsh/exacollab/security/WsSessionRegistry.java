package com.harsh.exacollab.security;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Binds verified user identity, server-issued clientId, and authorized room membership
 * to the server-side STOMP session ID (simpSessionId).
 */
@Service
public class WsSessionRegistry {

    private final Map<String, SessionInfo> sessions = new ConcurrentHashMap<>();

    public void registerSession(String sessionId, UUID userId, String username, String clientId) {
        registerSession(sessionId, userId, username, clientId, null, 0L);
    }

    public void registerSession(
            String sessionId,
            UUID userId,
            String username,
            String clientId,
            String tokenJti,
            long tokenVersion) {
        if (sessionId == null || sessionId.isBlank() || userId == null || clientId == null) {
            throw new IllegalArgumentException("Invalid WebSocket session registration details");
        }
        String normalizedJti = (tokenJti != null && !tokenJti.isBlank()) ? tokenJti : null;
        sessions.put(sessionId, new SessionInfo(sessionId, userId, username, clientId, normalizedJti, tokenVersion));
    }

    public Optional<SessionInfo> getSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(sessions.get(sessionId));
    }

    public void authorizeRoom(String sessionId, String roomId) {
        SessionInfo info = sessions.get(sessionId);
        if (info != null && roomId != null && !roomId.isBlank()) {
            info.authorizedRooms.add(roomId);
        }
    }

    public boolean isRoomAuthorized(String sessionId, String roomId) {
        SessionInfo info = sessions.get(sessionId);
        return info != null && roomId != null && info.authorizedRooms.contains(roomId);
    }

    public void revokeRoomAccess(UUID userId, String roomId) {
        if (userId == null || roomId == null) {
            return;
        }
        for (SessionInfo info : sessions.values()) {
            if (info.userId.equals(userId)) {
                info.authorizedRooms.remove(roomId);
            }
        }
    }

    public List<String> getSessionIdsForUserInRoom(UUID userId, String roomId) {
        if (userId == null || roomId == null) {
            return List.of();
        }
        List<String> matching = new ArrayList<>();
        for (SessionInfo info : sessions.values()) {
            if (info.userId.equals(userId) && info.authorizedRooms.contains(roomId)) {
                matching.add(info.sessionId);
            }
        }
        return matching;
    }

    public List<String> getSessionIdsForTokenJti(String tokenJti) {
        if (tokenJti == null || tokenJti.isBlank()) {
            return List.of();
        }
        List<String> matching = new ArrayList<>();
        for (SessionInfo info : sessions.values()) {
            if (tokenJti.equals(info.tokenJti)) {
                matching.add(info.sessionId);
            }
        }
        return matching;
    }

    public List<String> getSessionIdsForUser(UUID userId) {
        if (userId == null) {
            return List.of();
        }
        List<String> matching = new ArrayList<>();
        for (SessionInfo info : sessions.values()) {
            if (info.userId.equals(userId)) {
                matching.add(info.sessionId);
            }
        }
        return matching;
    }

    public List<String> getSessionIdsForUserBeforeVersion(UUID userId, long minimumTokenVersion) {
        if (userId == null) {
            return List.of();
        }
        List<String> matching = new ArrayList<>();
        for (SessionInfo info : sessions.values()) {
            if (info.userId.equals(userId) && info.tokenVersion < minimumTokenVersion) {
                matching.add(info.sessionId);
            }
        }
        return matching;
    }

    public Optional<SessionInfo> removeSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(sessions.remove(sessionId));
    }

    public static class SessionInfo {
        private final String sessionId;
        private final UUID userId;
        private final String username;
        private final String clientId;
        private final String tokenJti;
        private final long tokenVersion;
        private final Set<String> authorizedRooms = ConcurrentHashMap.newKeySet();

        public SessionInfo(
                String sessionId,
                UUID userId,
                String username,
                String clientId,
                String tokenJti,
                long tokenVersion) {
            this.sessionId = sessionId;
            this.userId = userId;
            this.username = username;
            this.clientId = clientId;
            this.tokenJti = tokenJti;
            this.tokenVersion = Math.max(0L, tokenVersion);
        }

        public String getSessionId() {
            return sessionId;
        }

        public UUID getUserId() {
            return userId;
        }

        public String getUsername() {
            return username;
        }

        public String getClientId() {
            return clientId;
        }

        public String getTokenJti() {
            return tokenJti;
        }

        public long getTokenVersion() {
            return tokenVersion;
        }
    }
}

