package com.harsh.exacollab.service;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class RoomPresenceService {

    private final SimpMessagingTemplate messagingTemplate;

    // Stores users currently present in each room, keyed by simpSessionId.
    private final Map<String, Map<String, Participant>> roomUsers =
            new ConcurrentHashMap<>();

    // Remembers which room each connection belongs to.
    private final Map<String, String> sessionRooms =
            new ConcurrentHashMap<>();

    public RoomPresenceService(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    /** Registers a verified participant when they join a room. */
    public void addUser(String roomId, String sessionId, String username, String clientId) {
        if (roomId == null || roomId.isBlank() || sessionId == null || sessionId.isBlank()) {
            return;
        }

        String previousRoomId = sessionRooms.get(sessionId);
        if (previousRoomId != null && !previousRoomId.equals(roomId)) {
            removeUser(sessionId);
        }

        Map<String, Participant> users = roomUsers.computeIfAbsent(
                roomId,
                key -> new ConcurrentHashMap<>()
        );

        String safeUsername = (username == null || username.isBlank()) ? "User" : username.trim();
        String safeClientId = (clientId == null || clientId.isBlank()) ? sessionId : clientId;

        Participant participant = new Participant(safeUsername, safeClientId);
        Participant previous = users.put(sessionId, participant);
        sessionRooms.put(sessionId, roomId);

        if (!participant.equals(previous)) {
            broadcastUsers(roomId);
        }
    }

    public List<String> getUsernamesInRoom(String roomId) {
        if (roomId == null || roomId.isBlank()) {
            return List.of();
        }
        Map<String, Participant> users = roomUsers.get(roomId);
        if (users == null) {
            return List.of();
        }
        return users.values().stream()
                .map(Participant::username)
                .distinct()
                .toList();
    }

    private void broadcastUsers(String roomId) {
        Map<String, Participant> users = roomUsers.get(roomId);

        List<String> usernames = users == null
                ? List.of()
                : users.values().stream()
                        .map(Participant::username)
                        .distinct()
                        .toList();

        messagingTemplate.convertAndSend(
                "/topic/rooms/" + roomId + "/presence",
                usernames
        );
    }

    /** Removes a participant when their WebSocket session disconnects or leaves. */
    public void removeUser(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }

        String roomId = sessionRooms.remove(sessionId);
        if (roomId == null) {
            return;
        }

        Map<String, Participant> users = roomUsers.get(roomId);
        if (users == null) {
            return;
        }

        Participant removed = users.remove(sessionId);
        if (users.isEmpty()) {
            roomUsers.remove(roomId, users);
        }

        if (removed != null) {
            messagingTemplate.convertAndSend(
                    "/topic/rooms/" + roomId + "/cursor-left",
                    removed.clientId()
            );
        }

        broadcastUsers(roomId);
    }

    public boolean isSessionPresent(String roomId, String sessionId) {
        if (roomId == null || sessionId == null) {
            return false;
        }
        Map<String, Participant> users = roomUsers.get(roomId);
        return users != null && users.containsKey(sessionId);
    }

    private record Participant(String username, String clientId) {
    }
}
