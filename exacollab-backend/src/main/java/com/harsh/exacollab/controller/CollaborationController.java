package com.harsh.exacollab.controller;

import com.harsh.exacollab.dto.CollaborationMessage;
import com.harsh.exacollab.dto.CursorMessage;
import com.harsh.exacollab.dto.DrawingDeltaMessage;
import com.harsh.exacollab.dto.DrawingSyncMessage;
import com.harsh.exacollab.dto.ElementLockMessage;
import com.harsh.exacollab.dto.SelectionMessage;
import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.entity.RoomState;
import com.harsh.exacollab.security.AuthenticatedUserPrincipal;
import com.harsh.exacollab.security.SecurityUtils;
import com.harsh.exacollab.security.WsSessionRegistry;
import com.harsh.exacollab.service.RoomAuthorizationService;
import com.harsh.exacollab.service.RoomLockService;
import com.harsh.exacollab.service.RoomPresenceService;
import com.harsh.exacollab.service.RoomStateService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.annotation.SubscribeMapping;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Controller
public class CollaborationController {

    private static final Logger log = LoggerFactory.getLogger(CollaborationController.class);
    private static final Pattern ELEMENT_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,120}$");

    private final SimpMessagingTemplate messagingTemplate;
    private final RoomStateService roomStateService;
    private final RoomPresenceService roomPresenceService;
    private final RoomLockService roomLockService;
    private final RoomAuthorizationService roomAuthorizationService;
    private final WsSessionRegistry wsSessionRegistry;

    public CollaborationController(
            SimpMessagingTemplate messagingTemplate,
            RoomStateService roomStateService,
            RoomPresenceService roomPresenceService,
            RoomLockService roomLockService,
            RoomAuthorizationService roomAuthorizationService,
            WsSessionRegistry wsSessionRegistry) {
        this.messagingTemplate = messagingTemplate;
        this.roomStateService = roomStateService;
        this.roomPresenceService = roomPresenceService;
        this.roomLockService = roomLockService;
        this.roomAuthorizationService = roomAuthorizationService;
        this.wsSessionRegistry = wsSessionRegistry;
    }

    @MessageMapping("/rooms/{roomId}/message")
    public void sendMessage(
            @DestinationVariable String roomId,
            @Header("simpSessionId") String sessionId,
            Principal principal,
            @Payload CollaborationMessage message) {

        WsSessionRegistry.SessionInfo session = requireAuthorizedSession(roomId, sessionId, principal, false);
        if (message == null || message.getContent() == null || message.getContent().isBlank()) {
            return;
        }
        String content = message.getContent().trim();
        if (content.length() > 2000) {
            throw new IllegalArgumentException("Message too long");
        }

        CollaborationMessage outgoing = new CollaborationMessage();
        outgoing.setSender(session.getUsername());
        outgoing.setContent(content);

        messagingTemplate.convertAndSend("/topic/rooms/" + roomId, outgoing);
    }

    @MessageMapping("/rooms/{roomId}/drawing-delta")
    public void syncDrawingDelta(
            @DestinationVariable String roomId,
            @Header("simpSessionId") String sessionId,
            Principal principal,
            @Payload DrawingDeltaMessage message) {

        WsSessionRegistry.SessionInfo session = requireAuthorizedSession(roomId, sessionId, principal, true);
        if (message == null) {
            return;
        }

        // Always enforce verified server-side username rather than client-supplied sender.
        message.setSender(session.getUsername());

        DrawingDeltaMessage acceptedMessage = roomStateService.mergeRoomDelta(
                roomId,
                sessionId,
                session.getUsername(),
                message
        );

        boolean hasUpdates = (acceptedMessage.getUpsertedElements() != null && !acceptedMessage.getUpsertedElements().isEmpty())
                || (acceptedMessage.getDeletedElementVersions() != null && !acceptedMessage.getDeletedElementVersions().isEmpty());

        if (hasUpdates) {
            messagingTemplate.convertAndSend("/topic/rooms/" + roomId + "/drawing-delta", acceptedMessage);
        }
    }

    @MessageMapping("/rooms/{roomId}/cursor")
    public void syncCursor(
            @DestinationVariable String roomId,
            @Header("simpSessionId") String sessionId,
            Principal principal,
            @Payload CursorMessage cursorMessage) {

        WsSessionRegistry.SessionInfo session = requireAuthorizedSession(roomId, sessionId, principal, false);
        if (cursorMessage == null || !Double.isFinite(cursorMessage.getX()) || !Double.isFinite(cursorMessage.getY())) {
            return;
        }

        cursorMessage.setSender(session.getUsername());
        cursorMessage.setCursorId(session.getClientId());
        cursorMessage.setSessionId(session.getClientId());

        messagingTemplate.convertAndSend("/topic/rooms/" + roomId + "/cursor", cursorMessage);
    }

    @MessageMapping("/rooms/{roomId}/selection")
    public void syncSelection(
            @DestinationVariable String roomId,
            @Header("simpSessionId") String sessionId,
            Principal principal,
            @Payload SelectionMessage message) {

        WsSessionRegistry.SessionInfo session = requireAuthorizedSession(roomId, sessionId, principal, false);
        if (message == null) {
            return;
        }

        List<String> sanitizedSelected = sanitizeIdList(message.getSelectedElementIds());
        List<String> sanitizedEditing = sanitizeIdList(message.getEditingElementIds());

        SelectionMessage outgoing = new SelectionMessage();
        outgoing.setSender(session.getUsername());
        outgoing.setClientId(session.getClientId());
        outgoing.setSessionId(session.getClientId());
        outgoing.setSelectedElementIds(sanitizedSelected);
        outgoing.setEditingElementIds(sanitizedEditing);

        messagingTemplate.convertAndSend("/topic/rooms/" + roomId + "/selection", outgoing);
    }

    @MessageMapping("/rooms/{roomId}/lock")
    public void requestElementLock(
            @DestinationVariable String roomId,
            @Header("simpSessionId") String sessionId,
            Principal principal,
            @Payload ElementLockMessage message) {

        WsSessionRegistry.SessionInfo session = requireAuthorizedSession(roomId, sessionId, principal, true);
        if (message == null || message.getElementId() == null
                || !ELEMENT_ID_PATTERN.matcher(message.getElementId()).matches()) {
            return;
        }

        boolean acquired = roomLockService.tryAcquireLock(
                roomId,
                message.getElementId(),
                sessionId,
                session.getUsername(),
                session.getClientId()
        );

        if (!acquired) {
            messagingTemplate.convertAndSend(
                    "/topic/rooms/" + roomId + "/locks",
                    (Object) Map.of(
                            "action", "DENIED",
                            "elementId", message.getElementId(),
                            "clientId", session.getClientId()
                    )
            );
        }
    }

    @MessageMapping("/rooms/{roomId}/unlock")
    public void releaseElementLock(
            @DestinationVariable String roomId,
            @Header("simpSessionId") String sessionId,
            Principal principal,
            @Payload ElementLockMessage message) {

        requireAuthorizedSession(roomId, sessionId, principal, true);
        if (message == null || message.getElementId() == null
                || !ELEMENT_ID_PATTERN.matcher(message.getElementId()).matches()) {
            return;
        }

        roomLockService.releaseLock(roomId, message.getElementId(), sessionId);
    }

    @SubscribeMapping("/rooms/{roomId}/drawing")
    public DrawingSyncMessage getLatestDrawing(
            @DestinationVariable String roomId,
            @Header("simpSessionId") String sessionId,
            Principal principal) {

        requireMemberSession(roomId, sessionId, principal);

        var savedState = roomStateService.getRoomState(roomId);
        if (savedState.isPresent()) {
            RoomState roomState = savedState.get();
            DrawingSyncMessage message = new DrawingSyncMessage();
            message.setSender(roomState.getSender());
            message.setElements(roomState.getElements());
            return message;
        }

        DrawingSyncMessage emptyDrawing = new DrawingSyncMessage();
        emptyDrawing.setSender("server");
        emptyDrawing.setElements(List.of());
        return emptyDrawing;
    }

    @MessageMapping("/rooms/{roomId}/join")
    public void joinRoom(
            @DestinationVariable String roomId,
            @Header("simpSessionId") String sessionId,
            Principal principal) {

        WsSessionRegistry.SessionInfo session = requireMemberSession(roomId, sessionId, principal);
        wsSessionRegistry.authorizeRoom(sessionId, roomId);
        roomPresenceService.addUser(roomId, sessionId, session.getUsername(), session.getClientId());
    }

    @MessageExceptionHandler({AccessDeniedException.class, IllegalArgumentException.class})
    public void handleSecurityOrValidationException(Exception ex) {
        log.warn("[WS] Rejected STOMP message: {}", ex.getMessage());
    }

    private WsSessionRegistry.SessionInfo requireMemberSession(
            String roomId,
            String sessionId,
            Principal principal) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(principal);
        WsSessionRegistry.SessionInfo session = wsSessionRegistry.getSession(sessionId)
                .filter(s -> s.getUserId().equals(user.userId()))
                .orElseThrow(() -> new AccessDeniedException("Unregistered WebSocket session"));

        roomAuthorizationService.requireMembership(roomId, session.getUserId());
        return session;
    }

    private WsSessionRegistry.SessionInfo requireAuthorizedSession(
            String roomId,
            String sessionId,
            Principal principal,
            boolean requireEditRole) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(principal);
        WsSessionRegistry.SessionInfo session = wsSessionRegistry.getSession(sessionId)
                .filter(s -> s.getUserId().equals(user.userId()))
                .orElseThrow(() -> new AccessDeniedException("Unregistered WebSocket session"));

        RoomMember membership = roomAuthorizationService.requireMembership(roomId, session.getUserId());
        if (!wsSessionRegistry.isRoomAuthorized(sessionId, roomId)) {
            throw new AccessDeniedException("Session is not authorized for this room");
        }
        if (requireEditRole && !membership.getRole().canEdit()) {
            throw new AccessDeniedException("Read-only room role cannot modify drawing");
        }
        return session;
    }

    private static List<String> sanitizeIdList(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return ids.stream()
                .filter(id -> id != null && ELEMENT_ID_PATTERN.matcher(id).matches())
                .limit(200)
                .toList();
    }
}
