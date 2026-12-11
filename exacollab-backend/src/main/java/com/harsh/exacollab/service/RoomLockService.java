package com.harsh.exacollab.service;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class RoomLockService {

    private static final int MAX_LOCKS_PER_ROOM = 2000;

    private final SimpMessagingTemplate messagingTemplate;

    // Stores collaborative locks, separated by room and elementId.
    private final Map<String, Map<String, ElementLock>> roomLocks =
            new ConcurrentHashMap<>();

    public RoomLockService(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    /** Attempts to acquire a collaborative lock bound to the server WebSocket session ID. */
    public boolean tryAcquireLock(
            String roomId,
            String elementId,
            String sessionId,
            String username,
            String clientId) {

        if (roomId == null || roomId.isBlank()
                || elementId == null || elementId.isBlank()
                || sessionId == null || sessionId.isBlank()
                || clientId == null || clientId.isBlank()) {
            return false;
        }

        Map<String, ElementLock> locks = roomLocks.computeIfAbsent(
                roomId,
                key -> new ConcurrentHashMap<>()
        );

        String safeUsername = (username == null || username.isBlank())
                ? "User"
                : username.trim();

        ElementLock existingLock = locks.get(elementId);
        if (existingLock != null) {
            return existingLock.sessionId.equals(sessionId);
        }

        if (locks.size() >= MAX_LOCKS_PER_ROOM) {
            return false;
        }

        ElementLock newLock = new ElementLock(sessionId, safeUsername, clientId);
        existingLock = locks.putIfAbsent(elementId, newLock);
        if (existingLock != null) {
            return existingLock.sessionId.equals(sessionId);
        }

        messagingTemplate.convertAndSend(
                "/topic/rooms/" + roomId + "/locks",
                (Object) Map.of(
                        "action", "LOCKED",
                        "elementId", elementId,
                        "username", safeUsername,
                        "clientId", clientId
                )
        );

        return true;
    }

    /** Releases a collaborative lock only if owned by the requesting WebSocket session. */
    public boolean releaseLock(
            String roomId,
            String elementId,
            String sessionId) {

        if (roomId == null || elementId == null || sessionId == null) {
            return false;
        }

        Map<String, ElementLock> locks = roomLocks.get(roomId);
        if (locks == null) {
            return false;
        }

        ElementLock existingLock = locks.get(elementId);
        if (existingLock == null || !existingLock.sessionId.equals(sessionId)) {
            return false;
        }

        if (!locks.remove(elementId, existingLock)) {
            return false;
        }

        messagingTemplate.convertAndSend(
                "/topic/rooms/" + roomId + "/locks",
                (Object) Map.of(
                        "action", "UNLOCKED",
                        "elementId", elementId,
                        "username", existingLock.username,
                        "clientId", existingLock.clientId
                )
        );

        if (locks.isEmpty()) {
            roomLocks.remove(roomId, locks);
        }

        return true;
    }

    /** Checks whether a WebSocket session owns an element lock. */
    public boolean ownsLock(
            String roomId,
            String elementId,
            String sessionId) {

        if (roomId == null || elementId == null || sessionId == null) {
            return false;
        }

        Map<String, ElementLock> locks = roomLocks.get(roomId);
        if (locks == null) {
            return false;
        }

        ElementLock lock = locks.get(elementId);
        return lock != null && lock.sessionId.equals(sessionId);
    }

    /** Releases every collaborative lock owned by a disconnected or evicted session. */
    public void releaseLocksForSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }

        for (Map.Entry<String, Map<String, ElementLock>> roomEntry : roomLocks.entrySet()) {
            String roomId = roomEntry.getKey();
            Map<String, ElementLock> locks = roomEntry.getValue();

            for (Map.Entry<String, ElementLock> lockEntry : locks.entrySet()) {
                String elementId = lockEntry.getKey();
                ElementLock lock = lockEntry.getValue();

                if (lock.sessionId.equals(sessionId) && locks.remove(elementId, lock)) {
                    messagingTemplate.convertAndSend(
                            "/topic/rooms/" + roomId + "/locks",
                            (Object) Map.of(
                                    "action", "UNLOCKED",
                                    "elementId", elementId,
                                    "username", lock.username,
                                    "clientId", lock.clientId
                            )
                    );
                }
            }

            if (locks.isEmpty()) {
                roomLocks.remove(roomId, locks);
            }
        }
    }

    private static class ElementLock {
        private final String sessionId;
        private final String username;
        private final String clientId;

        ElementLock(String sessionId, String username, String clientId) {
            this.sessionId = sessionId;
            this.username = username;
            this.clientId = clientId;
        }
    }
}
