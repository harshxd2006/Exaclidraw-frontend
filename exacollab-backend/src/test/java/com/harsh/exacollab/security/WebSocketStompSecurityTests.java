package com.harsh.exacollab.security;

import com.harsh.exacollab.controller.CollaborationController;
import com.harsh.exacollab.dto.CursorMessage;
import com.harsh.exacollab.dto.DrawingDeltaMessage;
import com.harsh.exacollab.dto.ElementLockMessage;
import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.entity.RoomRole;
import com.harsh.exacollab.service.RoomAuthorizationService;
import com.harsh.exacollab.service.RoomLockService;
import com.harsh.exacollab.service.RoomPresenceService;
import com.harsh.exacollab.service.RoomStateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.socket.WebSocketHandler;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WebSocketStompSecurityTests {

    private WsTicketService wsTicketService;
    private WsSessionRegistry wsSessionRegistry;
    private WsAuthHandshakeInterceptor handshakeInterceptor;
    private RoomAuthorizationService roomAuthorizationService;
    private StompSecurityChannelInterceptor channelInterceptor;
    private SimpMessagingTemplate messagingTemplate;
    private RoomLockService roomLockService;
    private RoomPresenceService roomPresenceService;
    private RoomStateService roomStateService;
    private CollaborationController collaborationController;

    private UUID aliceId;
    private UUID bobId;
    private final String roomId = "room-secret-01";

    @BeforeEach
    void setUp() {
        aliceId = UUID.randomUUID();
        bobId = UUID.randomUUID();

        wsTicketService = new WsTicketService(30);
        wsSessionRegistry = new WsSessionRegistry();
        handshakeInterceptor = new WsAuthHandshakeInterceptor(wsTicketService);
        roomAuthorizationService = mock(RoomAuthorizationService.class);
        channelInterceptor = new StompSecurityChannelInterceptor(wsSessionRegistry, roomAuthorizationService);

        messagingTemplate = mock(SimpMessagingTemplate.class);
        roomLockService = new RoomLockService(messagingTemplate);
        roomPresenceService = new RoomPresenceService(messagingTemplate);
        roomStateService = mock(RoomStateService.class);

        collaborationController = new CollaborationController(
                messagingTemplate,
                roomStateService,
                roomPresenceService,
                roomLockService,
                roomAuthorizationService,
                wsSessionRegistry
        );
    }

    @Test
    void handshakeRejectsMissingInvalidAndReplayedTickets() {
        WebSocketHandler handler = mock(WebSocketHandler.class);

        MockHttpServletRequest missingReq = new MockHttpServletRequest("GET", "/ws");
        ServerHttpResponse res1 = mock(ServerHttpResponse.class);
        assertFalse(handshakeInterceptor.beforeHandshake(
                new ServletServerHttpRequest(missingReq), res1, handler, new HashMap<>()));
        verify(res1).setStatusCode(HttpStatus.UNAUTHORIZED);

        MockHttpServletRequest badReq = new MockHttpServletRequest("GET", "/ws");
        badReq.setParameter("ticket", "forged-ticket");
        ServerHttpResponse res2 = mock(ServerHttpResponse.class);
        assertFalse(handshakeInterceptor.beforeHandshake(
                new ServletServerHttpRequest(badReq), res2, handler, new HashMap<>()));
        verify(res2).setStatusCode(HttpStatus.UNAUTHORIZED);

        WsTicketService.WsTicket valid = wsTicketService.issueTicket(aliceId, "alice");
        MockHttpServletRequest validReq = new MockHttpServletRequest("GET", "/ws");
        validReq.setParameter("ticket", valid.ticket());
        Map<String, Object> attrs = new HashMap<>();
        assertTrue(handshakeInterceptor.beforeHandshake(
                new ServletServerHttpRequest(validReq), mock(ServerHttpResponse.class), handler, attrs));

        // Replay must fail (single-use ticket).
        ServerHttpResponse resReplay = mock(ServerHttpResponse.class);
        assertFalse(handshakeInterceptor.beforeHandshake(
                new ServletServerHttpRequest(validReq), resReplay, handler, new HashMap<>()));
        verify(resReplay).setStatusCode(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void stompSubscribeAndSendRejectUnauthorizedRoomAndWildcardTopics() {
        AuthenticatedUserPrincipal bobPrincipal = new AuthenticatedUserPrincipal(bobId, "bob");
        String bobSessionId = "sess-bob";
        MessageChannel channel = mock(MessageChannel.class);

        Message<?> connectMsg = stompFrame(StompCommand.CONNECT, bobSessionId, bobPrincipal, null,
                Map.of(WsAuthHandshakeInterceptor.ATTR_CLIENT_ID, "client-bob"));
        channelInterceptor.preSend(connectMsg, channel);

        when(roomAuthorizationService.isMember(roomId, bobId)).thenReturn(false);
        when(roomAuthorizationService.getMembership(roomId, bobId)).thenReturn(Optional.empty());

        Message<?> subDelta = stompFrame(StompCommand.SUBSCRIBE, bobSessionId, bobPrincipal,
                "/topic/rooms/" + roomId + "/drawing-delta", Map.of());
        assertThrows(AccessDeniedException.class, () -> channelInterceptor.preSend(subDelta, channel));

        Message<?> subSnapshot = stompFrame(StompCommand.SUBSCRIBE, bobSessionId, bobPrincipal,
                "/app/rooms/" + roomId + "/drawing", Map.of());
        assertThrows(AccessDeniedException.class, () -> channelInterceptor.preSend(subSnapshot, channel));

        Message<?> subWildcard = stompFrame(StompCommand.SUBSCRIBE, bobSessionId, bobPrincipal,
                "/topic/rooms/*", Map.of());
        assertThrows(AccessDeniedException.class, () -> channelInterceptor.preSend(subWildcard, channel));

        Message<?> sendDelta = stompFrame(StompCommand.SEND, bobSessionId, bobPrincipal,
                "/app/rooms/" + roomId + "/drawing-delta", Map.of());
        assertThrows(AccessDeniedException.class, () -> channelInterceptor.preSend(sendDelta, channel));
    }

    @Test
    void stompSendRequiresSessionJoinedAndEditPermission() {
        AuthenticatedUserPrincipal viewerPrincipal = new AuthenticatedUserPrincipal(bobId, "bob");
        String viewerSessionId = "sess-viewer";
        MessageChannel channel = mock(MessageChannel.class);

        channelInterceptor.preSend(stompFrame(StompCommand.CONNECT, viewerSessionId, viewerPrincipal, null,
                Map.of(WsAuthHandshakeInterceptor.ATTR_CLIENT_ID, "client-bob")), channel);

        RoomMember viewerMember = new RoomMember();
        viewerMember.setRoomId(roomId);
        viewerMember.setUserId(bobId);
        viewerMember.setRole(RoomRole.VIEWER);

        when(roomAuthorizationService.getMembership(roomId, bobId)).thenReturn(Optional.of(viewerMember));

        // Sending delta before joining must be rejected.
        Message<?> sendDeltaBeforeJoin = stompFrame(StompCommand.SEND, viewerSessionId, viewerPrincipal,
                "/app/rooms/" + roomId + "/drawing-delta", Map.of());
        assertThrows(AccessDeniedException.class, () -> channelInterceptor.preSend(sendDeltaBeforeJoin, channel));

        // Join binds room to session.
        channelInterceptor.preSend(stompFrame(StompCommand.SEND, viewerSessionId, viewerPrincipal,
                "/app/rooms/" + roomId + "/join", Map.of()), channel);

        // Read-only VIEWER still cannot mutate drawing or acquire locks.
        assertThrows(AccessDeniedException.class, () -> channelInterceptor.preSend(sendDeltaBeforeJoin, channel));
    }

    @Test
    void controllerOverridesSpoofedIdentityAndProtectsLocksAcrossSessions() {
        AuthenticatedUserPrincipal alice = new AuthenticatedUserPrincipal(aliceId, "alice");
        AuthenticatedUserPrincipal bob = new AuthenticatedUserPrincipal(bobId, "bob");

        wsSessionRegistry.registerSession("sess-alice", aliceId, "alice", "server-client-alice");
        wsSessionRegistry.authorizeRoom("sess-alice", roomId);

        wsSessionRegistry.registerSession("sess-bob", bobId, "bob", "server-client-bob");
        wsSessionRegistry.authorizeRoom("sess-bob", roomId);

        RoomMember aliceMember = new RoomMember();
        aliceMember.setRoomId(roomId);
        aliceMember.setUserId(aliceId);
        aliceMember.setRole(RoomRole.OWNER);

        RoomMember bobMember = new RoomMember();
        bobMember.setRoomId(roomId);
        bobMember.setUserId(bobId);
        bobMember.setRole(RoomRole.EDITOR);

        when(roomAuthorizationService.requireMembership(roomId, aliceId)).thenReturn(aliceMember);
        when(roomAuthorizationService.requireMembership(roomId, bobId)).thenReturn(bobMember);

        // Bob tries to spoof Alice's name and cursorId on cursor update.
        CursorMessage spoofedCursor = new CursorMessage();
        spoofedCursor.setSender("alice");
        spoofedCursor.setCursorId("server-client-alice");
        spoofedCursor.setX(100.0);
        spoofedCursor.setY(200.0);

        collaborationController.syncCursor(roomId, "sess-bob", bob, spoofedCursor);

        ArgumentCaptor<CursorMessage> cursorCaptor = ArgumentCaptor.forClass(CursorMessage.class);
        verify(messagingTemplate).convertAndSend(eq("/topic/rooms/" + roomId + "/cursor"), cursorCaptor.capture());
        assertEquals("bob", cursorCaptor.getValue().getSender());
        assertEquals("server-client-bob", cursorCaptor.getValue().getCursorId());
        assertNotEquals("sess-bob", cursorCaptor.getValue().getSessionId());

        // Alice acquires a lock on el-1; Bob sends spoofed unlock and lock requests.
        ElementLockMessage aliceLock = new ElementLockMessage();
        aliceLock.setElementId("el-1");
        collaborationController.requestElementLock(roomId, "sess-alice", alice, aliceLock);
        assertTrue(roomLockService.ownsLock(roomId, "el-1", "sess-alice"));

        ElementLockMessage bobUnlock = new ElementLockMessage();
        bobUnlock.setElementId("el-1");
        collaborationController.releaseElementLock(roomId, "sess-bob", bob, bobUnlock);

        // Lock must STILL belong to Alice.
        assertTrue(roomLockService.ownsLock(roomId, "el-1", "sess-alice"));
        assertFalse(roomLockService.ownsLock(roomId, "el-1", "sess-bob"));

        // Delta spoofed sender is replaced with verified username before passing to RoomStateService.
        DrawingDeltaMessage delta = new DrawingDeltaMessage();
        delta.setSender("alice");
        delta.setUpsertedElements(List.of());
        when(roomStateService.mergeRoomDelta(anyString(), anyString(), anyString(), any()))
                .thenReturn(new DrawingDeltaMessage());

        collaborationController.syncDrawingDelta(roomId, "sess-bob", bob, delta);
        verify(roomStateService).mergeRoomDelta(eq(roomId), eq("sess-bob"), eq("bob"), any());
    }

    private static Message<?> stompFrame(
            StompCommand command,
            String sessionId,
            AuthenticatedUserPrincipal user,
            String destination,
            Map<String, Object> sessionAttrs) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setSessionId(sessionId);
        accessor.setUser(user);
        if (destination != null) {
            accessor.setDestination(destination);
        }
        accessor.setSessionAttributes(new HashMap<>(sessionAttrs));
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}

