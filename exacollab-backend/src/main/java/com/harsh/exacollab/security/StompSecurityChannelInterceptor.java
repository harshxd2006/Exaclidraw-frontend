package com.harsh.exacollab.security;

import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.service.RoomAuthorizationService;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Enforces authentication and room membership on every STOMP CONNECT, SUBSCRIBE, and SEND frame.
 */
@Component
public class StompSecurityChannelInterceptor implements ChannelInterceptor {

    public static final String READ_ONLY_DENIED_MESSAGE = "Read-only room members cannot modify elements";

    private static final Pattern TOPIC_ROOM_PATTERN = Pattern.compile(
            "^/topic/rooms/([a-zA-Z0-9_-]{3,80})/(drawing|presence|cursor|cursor-left|drawing-delta|selection|locks|members)$"
    );
    private static final Pattern APP_SUBSCRIBE_ROOM_PATTERN = Pattern.compile(
            "^/app/rooms/([a-zA-Z0-9_-]{3,80})/(drawing|presence)$"
    );
    private static final Pattern APP_SEND_ROOM_PATTERN = Pattern.compile(
            "^/app/rooms/([a-zA-Z0-9_-]{3,80})/(join|message|drawing-delta|cursor|selection|lock|unlock)$"
    );

    private final WsSessionRegistry wsSessionRegistry;
    private final RoomAuthorizationService roomAuthorizationService;

    public StompSecurityChannelInterceptor(
            WsSessionRegistry wsSessionRegistry,
            RoomAuthorizationService roomAuthorizationService) {
        this.wsSessionRegistry = wsSessionRegistry;
        this.roomAuthorizationService = roomAuthorizationService;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        StompCommand command = accessor.getCommand();
        if (command == StompCommand.CONNECT) {
            handleConnect(accessor);
        } else if (command == StompCommand.SUBSCRIBE) {
            handleSubscribe(accessor);
        } else if (command == StompCommand.SEND) {
            handleSend(accessor);
        }

        return message;
    }

    private void handleConnect(StompHeaderAccessor accessor) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(accessor.getUser());
        String sessionId = accessor.getSessionId();
        Map<String, Object> attrs = accessor.getSessionAttributes();
        Object clientIdObj = attrs != null ? attrs.get(WsAuthHandshakeInterceptor.ATTR_CLIENT_ID) : null;

        if (sessionId == null || sessionId.isBlank() || !(clientIdObj instanceof String clientId) || clientId.isBlank()) {
            throw new AccessDeniedException("Missing authenticated WebSocket session state");
        }

        wsSessionRegistry.registerSession(
                sessionId,
                user.userId(),
                user.username(),
                clientId,
                user.tokenJti(),
                user.tokenVersion()
        );
    }

    private void handleSubscribe(StompHeaderAccessor accessor) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(accessor.getUser());
        String sessionId = requireSessionId(accessor);
        WsSessionRegistry.SessionInfo session = wsSessionRegistry.getSession(sessionId)
                .filter(s -> s.getUserId().equals(user.userId()))
                .orElseThrow(() -> new AccessDeniedException("WebSocket session not registered"));

        String destination = accessor.getDestination();
        if (destination == null) {
            throw new AccessDeniedException("Missing STOMP subscription destination");
        }

        String roomId = extractSubscribeRoomId(destination);
        if (roomId == null) {
            throw new AccessDeniedException("Subscription destination not permitted: " + destination);
        }

        if (!roomAuthorizationService.isMember(roomId, session.getUserId())) {
            throw new AccessDeniedException("Not authorized to subscribe to room");
        }

        wsSessionRegistry.authorizeRoom(sessionId, roomId);
    }

    private void handleSend(StompHeaderAccessor accessor) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(accessor.getUser());
        String sessionId = requireSessionId(accessor);
        WsSessionRegistry.SessionInfo session = wsSessionRegistry.getSession(sessionId)
                .filter(s -> s.getUserId().equals(user.userId()))
                .orElseThrow(() -> new AccessDeniedException("WebSocket session not registered"));

        String destination = accessor.getDestination();
        if (destination == null) {
            throw new AccessDeniedException("Missing STOMP destination");
        }

        Matcher matcher = APP_SEND_ROOM_PATTERN.matcher(destination);
        if (!matcher.matches()) {
            throw new AccessDeniedException("Send destination not permitted: " + destination);
        }

        String roomId = matcher.group(1);
        String action = matcher.group(2);

        RoomMember membership = roomAuthorizationService.getMembership(roomId, session.getUserId())
                .orElseThrow(() -> new AccessDeniedException("Not authorized to access this room"));

        if ("join".equals(action)) {
            wsSessionRegistry.authorizeRoom(sessionId, roomId);
            return;
        }

        if (!wsSessionRegistry.isRoomAuthorized(sessionId, roomId)) {
            throw new AccessDeniedException("Session has not joined this room");
        }

        if (("drawing-delta".equals(action) || "lock".equals(action) || "unlock".equals(action))
                && !membership.getRole().canEdit()) {
            throw new AccessDeniedException(READ_ONLY_DENIED_MESSAGE);
        }
    }

    private static String extractSubscribeRoomId(String destination) {
        Matcher topicMatcher = TOPIC_ROOM_PATTERN.matcher(destination);
        if (topicMatcher.matches()) {
            return topicMatcher.group(1);
        }
        Matcher appMatcher = APP_SUBSCRIBE_ROOM_PATTERN.matcher(destination);
        if (appMatcher.matches()) {
            return appMatcher.group(1);
        }
        return null;
    }

    private static String requireSessionId(StompHeaderAccessor accessor) {
        String sessionId = accessor.getSessionId();
        if (sessionId == null || sessionId.isBlank()) {
            throw new AccessDeniedException("Missing STOMP session ID");
        }
        return sessionId;
    }
}

