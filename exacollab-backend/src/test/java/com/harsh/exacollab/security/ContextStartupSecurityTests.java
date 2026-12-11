package com.harsh.exacollab.security;

import com.harsh.exacollab.config.WebSocketConfig;
import com.harsh.exacollab.entity.Room;
import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.entity.RoomRole;
import com.harsh.exacollab.listener.WebSocketEventListener;
import com.harsh.exacollab.repository.DrawingRepository;
import com.harsh.exacollab.repository.RevokedTokenRepository;
import com.harsh.exacollab.repository.RoomInviteRepository;
import com.harsh.exacollab.repository.RoomMemberRepository;
import com.harsh.exacollab.repository.RoomRepository;
import com.harsh.exacollab.repository.RoomStateRepository;
import com.harsh.exacollab.repository.UserRepository;
import com.harsh.exacollab.service.RoomAuthorizationService;
import com.harsh.exacollab.service.RoomLockService;
import com.harsh.exacollab.service.RoomPresenceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.main.allow-circular-references=false",
        "app.jwt.secret=test-jwt-secret-key-at-least-32-bytes-long-1234",
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
                + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
                + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration"
})
class ContextStartupSecurityTests {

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
    private ApplicationContext context;

    @Autowired
    private WebSocketConfig webSocketConfig;

    @Autowired
    private StompSecurityChannelInterceptor stompSecurityChannelInterceptor;

    @Autowired
    private RoomAuthorizationService roomAuthorizationService;

    @Autowired
    private RoomLockService roomLockService;

    @Autowired
    private RoomPresenceService roomPresenceService;

    @Autowired
    private WebSocketEventListener webSocketEventListener;

    @Autowired
    private WsSessionRegistry wsSessionRegistry;

    @Autowired
    private SimpMessagingTemplate simpMessagingTemplate;

    @Autowired
    private WsTransportSessionTracker wsTransportSessionTracker;

    @Test
    void fullWebSocketAndSecurityContextStartsWithoutCircularDependency() {
        assertNotNull(context);
        assertNotNull(webSocketConfig);
        assertNotNull(stompSecurityChannelInterceptor);
        assertNotNull(roomAuthorizationService);
        assertNotNull(roomLockService);
        assertNotNull(roomPresenceService);
        assertNotNull(webSocketEventListener);
        assertNotNull(simpMessagingTemplate);
    }

    @Test
    void memberRemovalEvictsWebSocketSessionAndReleasesLocksViaDomainEvent() throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        String roomId = "room-evict-test";

        Room room = new Room();
        room.setId(roomId);
        room.setName("Test Room");
        room.setOwnerId(ownerId);

        RoomMember ownerMember = new RoomMember();
        ownerMember.setRoomId(roomId);
        ownerMember.setUserId(ownerId);
        ownerMember.setRole(RoomRole.OWNER);

        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, ownerId)).thenReturn(Optional.of(ownerMember));
        when(roomMemberRepository.existsByRoomIdAndUserId(roomId, memberId)).thenReturn(true);

        WebSocketSession liveSocket = mock(WebSocketSession.class);
        when(liveSocket.getId()).thenReturn("sess-evict-1");
        when(liveSocket.isOpen()).thenReturn(true);
        WebSocketHandler decorated = wsTransportSessionTracker.decorate(mock(WebSocketHandler.class));
        decorated.afterConnectionEstablished(liveSocket);

        wsSessionRegistry.registerSession("sess-evict-1", memberId, "bob", "client-bob");
        wsSessionRegistry.authorizeRoom("sess-evict-1", roomId);
        roomPresenceService.addUser(roomId, "sess-evict-1", "bob", "client-bob");
        assertTrue(roomLockService.tryAcquireLock(roomId, "el-1", "sess-evict-1", "bob", "client-bob"));

        roomAuthorizationService.removeMember(roomId, ownerId, memberId);

        assertFalse(wsSessionRegistry.isRoomAuthorized("sess-evict-1", roomId));
        assertFalse(roomLockService.ownsLock(roomId, "el-1", "sess-evict-1"));
        verify(liveSocket).close(WebSocketEventListener.EVICTED_CLOSE_STATUS);
    }
}
