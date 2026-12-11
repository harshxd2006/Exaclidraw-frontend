package com.harsh.exacollab.security;

import com.harsh.exacollab.dto.RoomMembershipMessage;
import com.harsh.exacollab.entity.Room;
import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.entity.RoomRole;
import com.harsh.exacollab.entity.User;
import com.harsh.exacollab.repository.DrawingRepository;
import com.harsh.exacollab.repository.RevokedTokenRepository;
import com.harsh.exacollab.repository.RoomInviteRepository;
import com.harsh.exacollab.repository.RoomMemberRepository;
import com.harsh.exacollab.repository.RoomRepository;
import com.harsh.exacollab.repository.RoomStateRepository;
import com.harsh.exacollab.repository.UserRepository;
import com.harsh.exacollab.service.RoomLockService;
import com.harsh.exacollab.service.RoomPresenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.main.allow-circular-references=false",
        "app.jwt.secret=test-jwt-secret-key-at-least-32-bytes-long-1234",
        "app.cors.allowed-origins=http://localhost:3000",
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
                + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
                + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration"
})
class RealTimeRoleSyncSecurityTests {

    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private RevokedTokenRepository revokedTokenRepository;

    @MockitoBean
    private DrawingRepository drawingRepository;

    @MockitoBean
    private RoomRepository roomRepository;

    @MockitoBean
    private RoomMemberRepository roomMemberRepository;

    @MockitoBean
    private RoomInviteRepository roomInviteRepository;

    @MockitoBean
    private RoomStateRepository roomStateRepository;

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private StompSecurityChannelInterceptor stompInterceptor;

    @Autowired
    private RoomStompSubProtocolErrorHandler stompErrorHandler;

    @Autowired
    private WsSessionRegistry sessionRegistry;

    @Autowired
    private RoomLockService roomLockService;

    @Autowired
    private RoomPresenceService roomPresenceService;

    @MockitoSpyBean
    private SimpMessagingTemplate messagingTemplate;

    private MockMvc mockMvc;

    private String roomId;
    private UUID ownerId;
    private UUID bobId;
    private UUID carolId;
    private UUID outsiderId;
    private User ownerUser;
    private User bobUser;
    private User carolUser;
    private User outsiderUser;
    private Room room;
    private RoomMember ownerMember;
    private RoomMember bobMember;
    private RoomMember carolMember;

    private String ownerToken;
    private String bobToken;

    @BeforeEach
    void setUp() {
        reset(messagingTemplate);
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();

        roomId = "room-role-sync-" + UUID.randomUUID().toString().substring(0, 8);
        ownerId = UUID.randomUUID();
        bobId = UUID.randomUUID();
        carolId = UUID.randomUUID();
        outsiderId = UUID.randomUUID();

        ownerUser = createUser(ownerId, "alice_owner");
        bobUser = createUser(bobId, "bob_collab");
        carolUser = createUser(carolId, "carol_observer");
        outsiderUser = createUser(outsiderId, "outsider");

        room = new Room();
        room.setId(roomId);
        room.setName("Design Review");
        room.setOwnerId(ownerId);
        room.setPrivate(true);

        ownerMember = createMember(roomId, ownerId, RoomRole.OWNER);
        bobMember = createMember(roomId, bobId, RoomRole.EDITOR);
        carolMember = createMember(roomId, carolId, RoomRole.VIEWER);

        when(userRepository.findById(ownerId)).thenReturn(Optional.of(ownerUser));
        when(userRepository.findById(bobId)).thenReturn(Optional.of(bobUser));
        when(userRepository.findById(carolId)).thenReturn(Optional.of(carolUser));
        when(userRepository.findById(outsiderId)).thenReturn(Optional.of(outsiderUser));
        when(revokedTokenRepository.existsById(any())).thenReturn(false);

        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, ownerId)).thenReturn(Optional.of(ownerMember));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, bobId)).thenReturn(Optional.of(bobMember));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, carolId)).thenReturn(Optional.of(carolMember));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, outsiderId)).thenReturn(Optional.empty());
        when(roomMemberRepository.existsByRoomIdAndUserId(roomId, ownerId)).thenReturn(true);
        when(roomMemberRepository.existsByRoomIdAndUserId(roomId, bobId)).thenReturn(true);
        when(roomMemberRepository.existsByRoomIdAndUserId(roomId, carolId)).thenReturn(true);
        when(roomMemberRepository.existsByRoomIdAndUserId(roomId, outsiderId)).thenReturn(false);
        when(roomMemberRepository.findByRoomId(roomId)).thenReturn(List.of(ownerMember, bobMember, carolMember));
        when(roomMemberRepository.save(any(RoomMember.class))).thenAnswer(inv -> inv.getArgument(0));

        ownerToken = jwtService.generateToken(ownerId, "alice_owner", 1L);
        bobToken = jwtService.generateToken(bobId, "bob_collab", 1L);
    }

    @Test
    void editorToViewerBroadcastsUpdateReleasesLocksAndTranslatesStompErrorCleanly() {
        String sessOwner = "sess-owner-" + UUID.randomUUID();
        String sessBob = "sess-bob-" + UUID.randomUUID();
        String sessCarol = "sess-carol-" + UUID.randomUUID();

        registerJoinedSession(sessOwner, ownerUser, "client-owner");
        registerJoinedSession(sessBob, bobUser, "client-bob");
        registerJoinedSession(sessCarol, carolUser, "client-carol");

        // Bob holds a collaborative lock as an EDITOR before being downgraded.
        assertTrue(roomLockService.tryAcquireLock(roomId, "rect-1", sessBob, "bob_collab", "client-bob"));
        assertTrue(roomLockService.ownsLock(roomId, "rect-1", sessBob));

        // 1. Owner updates Bob EDITOR -> VIEWER via REST API.
        assertDoesNotThrowPerformRoleChange(ownerToken, bobId, "VIEWER", 200);
        assertEquals(RoomRole.VIEWER, bobMember.getRole());

        // 2. Real-time membership update broadcast to /topic/rooms/{roomId}/members.
        ArgumentCaptor<RoomMembershipMessage> msgCaptor = ArgumentCaptor.forClass(RoomMembershipMessage.class);
        verify(messagingTemplate, atLeastOnce()).convertAndSend(
                eq("/topic/rooms/" + roomId + "/members"),
                msgCaptor.capture()
        );
        RoomMembershipMessage broadcast = msgCaptor.getValue();
        assertEquals(roomId, broadcast.roomId());
        assertEquals(bobId, broadcast.userId());
        assertEquals("bob_collab", broadcast.username());
        assertEquals(RoomRole.VIEWER, broadcast.role());
        assertEquals("ROLE_UPDATED", broadcast.action());

        // 3. Bob's collaborative lock was automatically released, while all 3 sessions stay registered for viewing.
        assertFalse(roomLockService.ownsLock(roomId, "rect-1", sessBob));
        assertTrue(sessionRegistry.isRoomAuthorized(sessOwner, roomId));
        assertTrue(sessionRegistry.isRoomAuthorized(sessBob, roomId));
        assertTrue(sessionRegistry.isRoomAuthorized(sessCarol, roomId));

        // 4. Bob can still subscribe to drawing and members topics in VIEWER mode.
        MessageChannel channel = mock(MessageChannel.class);
        AuthenticatedUserPrincipal bobPrincipal = new AuthenticatedUserPrincipal(bobId, "bob_collab");
        stompInterceptor.preSend(
                stompFrame(StompCommand.SUBSCRIBE, sessBob, bobPrincipal, "/topic/rooms/" + roomId + "/members"),
                channel
        );
        stompInterceptor.preSend(
                stompFrame(StompCommand.SUBSCRIBE, sessBob, bobPrincipal, "/topic/rooms/" + roomId + "/drawing"),
                channel
        );

        // 5. If Bob's session attempts a stale mutation SEND, interceptor rejects it and STOMP error handler
        // hides ExecutorSubscribableChannel wrapper details behind structured READ_ONLY code.
        Message<byte[]> staleDelta = stompFrame(
                StompCommand.SEND,
                sessBob,
                bobPrincipal,
                "/app/rooms/" + roomId + "/drawing-delta"
        );
        AccessDeniedException denied = assertThrows(
                AccessDeniedException.class,
                () -> stompInterceptor.preSend(staleDelta, channel)
        );
        assertEquals(StompSecurityChannelInterceptor.READ_ONLY_DENIED_MESSAGE, denied.getMessage());

        MessageDeliveryException wrapped = new MessageDeliveryException(
                staleDelta,
                "Failed to send message to ExecutorSubscribableChannel[clientInboundChannel]",
                denied
        );
        Message<byte[]> errorFrame = stompErrorHandler.handleClientMessageProcessingError(staleDelta, wrapped);
        assertNotNull(errorFrame);
        StompHeaderAccessor errHeaders = StompHeaderAccessor.wrap(errorFrame);
        assertEquals(StompSecurityChannelInterceptor.READ_ONLY_DENIED_MESSAGE, errHeaders.getMessage());
        assertEquals("READ_ONLY", errHeaders.getFirstNativeHeader("x-error-code"));
    }

    @Test
    void viewerToEditorBroadcastsUpdateAndAllowsImmediateEditingWithoutReconnect() {
        bobMember.setRole(RoomRole.VIEWER);
        String sessBob = "sess-bob-up-" + UUID.randomUUID();
        registerJoinedSession(sessBob, bobUser, "client-bob-up");

        MessageChannel channel = mock(MessageChannel.class);
        AuthenticatedUserPrincipal bobPrincipal = new AuthenticatedUserPrincipal(bobId, "bob_collab");
        Message<byte[]> deltaFrame = stompFrame(
                StompCommand.SEND,
                sessBob,
                bobPrincipal,
                "/app/rooms/" + roomId + "/drawing-delta"
        );

        // Rejected while VIEWER.
        assertThrows(AccessDeniedException.class, () -> stompInterceptor.preSend(deltaFrame, channel));

        // Owner promotes Bob VIEWER -> EDITOR.
        assertDoesNotThrowPerformRoleChange(ownerToken, bobId, "EDITOR", 200);
        assertEquals(RoomRole.EDITOR, bobMember.getRole());

        ArgumentCaptor<RoomMembershipMessage> msgCaptor = ArgumentCaptor.forClass(RoomMembershipMessage.class);
        verify(messagingTemplate, atLeastOnce()).convertAndSend(
                eq("/topic/rooms/" + roomId + "/members"),
                msgCaptor.capture()
        );
        assertEquals(RoomRole.EDITOR, msgCaptor.getValue().role());
        assertEquals("ROLE_UPDATED", msgCaptor.getValue().action());

        // Same already-connected session can immediately send drawing mutations and acquire locks without reconnect.
        stompInterceptor.preSend(deltaFrame, channel);
        stompInterceptor.preSend(
                stompFrame(StompCommand.SEND, sessBob, bobPrincipal, "/app/rooms/" + roomId + "/lock"),
                channel
        );
    }

    @Test
    void nonOwnerCannotChangeMemberRole() throws Exception {
        mockMvc.perform(put("/api/rooms/" + roomId + "/members/" + carolId)
                        .header("Authorization", "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"EDITOR\"}"))
                .andExpect(status().isForbidden());

        assertEquals(RoomRole.VIEWER, carolMember.getRole());
        verify(messagingTemplate, never()).convertAndSend(
                eq("/topic/rooms/" + roomId + "/members"),
                any(Object.class)
        );
    }

    @Test
    void outsiderCannotSubscribeToRoomMembersTopic() {
        String sessOut = "sess-out-" + UUID.randomUUID();
        AuthenticatedUserPrincipal outPrincipal = new AuthenticatedUserPrincipal(outsiderId, "outsider");
        MessageChannel channel = mock(MessageChannel.class);
        stompInterceptor.preSend(
                stompFrameConnect(sessOut, outPrincipal, "client-out"),
                channel
        );

        assertThrows(AccessDeniedException.class, () -> stompInterceptor.preSend(
                stompFrame(StompCommand.SUBSCRIBE, sessOut, outPrincipal, "/topic/rooms/" + roomId + "/members"),
                channel
        ));
    }

    private void assertDoesNotThrowPerformRoleChange(String bearerToken, UUID targetId, String nextRole, int expectedStatus) {
        try {
            mockMvc.perform(put("/api/rooms/" + roomId + "/members/" + targetId)
                            .header("Authorization", "Bearer " + bearerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"role\":\"" + nextRole + "\"}"))
                    .andExpect(status().is(expectedStatus))
                    .andExpect(jsonPath("$.role").value(nextRole));
        } catch (Exception e) {
            throw new AssertionError("Failed role change request", e);
        }
    }

    private void registerJoinedSession(String sessionId, User user, String clientId) {
        AuthenticatedUserPrincipal principal = new AuthenticatedUserPrincipal(user.getId(), user.getUsername());
        MessageChannel channel = mock(MessageChannel.class);
        stompInterceptor.preSend(stompFrameConnect(sessionId, principal, clientId), channel);
        stompInterceptor.preSend(
                stompFrame(StompCommand.SEND, sessionId, principal, "/app/rooms/" + roomId + "/join"),
                channel
        );
        roomPresenceService.addUser(roomId, sessionId, clientId, user.getUsername());
    }

    private static User createUser(UUID id, String username) {
        User u = new User();
        u.setId(id);
        u.setUsername(username);
        u.setPasswordHash("hashed");
        u.setEnabled(true);
        u.setTokenVersion(1L);
        return u;
    }

    private static RoomMember createMember(String roomId, UUID userId, RoomRole role) {
        RoomMember m = new RoomMember();
        m.setRoomId(roomId);
        m.setUserId(userId);
        m.setRole(role);
        return m;
    }

    private static Message<byte[]> stompFrameConnect(String sessionId, AuthenticatedUserPrincipal principal, String clientId) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setSessionId(sessionId);
        accessor.setUser(principal);
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(WsAuthHandshakeInterceptor.ATTR_CLIENT_ID, clientId);
        accessor.setSessionAttributes(attrs);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private static Message<byte[]> stompFrame(
            StompCommand command,
            String sessionId,
            AuthenticatedUserPrincipal principal,
            String destination) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setSessionId(sessionId);
        accessor.setUser(principal);
        accessor.setDestination(destination);
        accessor.setSessionAttributes(new HashMap<>());
        return MessageBuilder.createMessage("{}".getBytes(StandardCharsets.UTF_8), accessor.getMessageHeaders());
    }
}
