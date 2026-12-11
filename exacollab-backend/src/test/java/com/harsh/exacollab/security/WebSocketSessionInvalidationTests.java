package com.harsh.exacollab.security;

import com.harsh.exacollab.config.WebSocketConfig;
import com.harsh.exacollab.entity.RevokedToken;
import com.harsh.exacollab.entity.Room;
import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.entity.RoomRole;
import com.harsh.exacollab.entity.User;
import com.harsh.exacollab.listener.WebSocketEventListener;
import com.harsh.exacollab.repository.DrawingRepository;
import com.harsh.exacollab.repository.RevokedTokenRepository;
import com.harsh.exacollab.repository.RoomInviteRepository;
import com.harsh.exacollab.repository.RoomMemberRepository;
import com.harsh.exacollab.repository.RoomRepository;
import com.harsh.exacollab.repository.RoomStateRepository;
import com.harsh.exacollab.repository.UserRepository;
import com.harsh.exacollab.service.JwtRevocationService;
import com.harsh.exacollab.service.RoomLockService;
import com.harsh.exacollab.service.RoomPresenceService;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
class WebSocketSessionInvalidationTests {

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
    private JwtRevocationService jwtRevocationService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private WsAuthHandshakeInterceptor handshakeInterceptor;

    @Autowired
    private StompSecurityChannelInterceptor stompInterceptor;

    @Autowired
    private WsTransportSessionTracker transportTracker;

    @Autowired
    private WsSessionRegistry sessionRegistry;

    @Autowired
    private RoomLockService roomLockService;

    @Autowired
    private RoomPresenceService roomPresenceService;

    @Autowired
    private WebSocketConfig webSocketConfig;

    private MockMvc mockMvc;
    private final Map<String, RevokedToken> revokedStore = new ConcurrentHashMap<>();

    private UUID aliceId;
    private UUID bobId;
    private User alice;
    private User bob;
    private final String roomId = "room-ws-invalid-01";

    @BeforeEach
    void setUp() {
        assertNotNull(webSocketConfig);
        revokedStore.clear();
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();

        aliceId = UUID.randomUUID();
        bobId = UUID.randomUUID();

        alice = new User();
        alice.setId(aliceId);
        alice.setUsername("alice");
        alice.setPasswordHash(passwordEncoder.encode("StrongPass123!"));
        alice.setEnabled(true);
        alice.setTokenVersion(0L);

        bob = new User();
        bob.setId(bobId);
        bob.setUsername("bob");
        bob.setPasswordHash(passwordEncoder.encode("StrongPass456!"));
        bob.setEnabled(true);
        bob.setTokenVersion(0L);

        Room room = new Room();
        room.setId(roomId);
        room.setName("WS Invalidation Room");
        room.setOwnerId(aliceId);

        RoomMember aliceMember = new RoomMember();
        aliceMember.setRoomId(roomId);
        aliceMember.setUserId(aliceId);
        aliceMember.setRole(RoomRole.OWNER);

        RoomMember bobMember = new RoomMember();
        bobMember.setRoomId(roomId);
        bobMember.setUserId(bobId);
        bobMember.setRole(RoomRole.EDITOR);

        when(userRepository.findById(aliceId)).thenAnswer(inv -> Optional.ofNullable(alice));
        when(userRepository.findById(bobId)).thenAnswer(inv -> Optional.ofNullable(bob));
        when(userRepository.findByUsernameLower("alice")).thenAnswer(inv -> Optional.ofNullable(alice));
        when(userRepository.findByUsernameLower("bob")).thenAnswer(inv -> Optional.ofNullable(bob));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, aliceId)).thenReturn(Optional.of(aliceMember));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, bobId)).thenReturn(Optional.of(bobMember));
        when(roomMemberRepository.existsByRoomIdAndUserId(roomId, aliceId)).thenReturn(true);
        when(roomMemberRepository.existsByRoomIdAndUserId(roomId, bobId)).thenReturn(true);

        when(revokedTokenRepository.existsById(anyString()))
                .thenAnswer(inv -> revokedStore.containsKey(inv.getArgument(0)));
        when(revokedTokenRepository.existsByJtiAndExpiresAtAfter(anyString(), any(Instant.class)))
                .thenAnswer(inv -> {
                    RevokedToken entry = revokedStore.get((String) inv.getArgument(0));
                    return entry != null && entry.getExpiresAt().isAfter(inv.getArgument(1));
                });
        when(revokedTokenRepository.save(any(RevokedToken.class))).thenAnswer(inv -> {
            RevokedToken rt = inv.getArgument(0);
            revokedStore.put(rt.getJti(), rt);
            return rt;
        });
    }

    @Test
    void logoutClosesMatchingSessionRevokesTicketsReleasesLocksCleansPresenceAndPreservesOtherSessions() throws Exception {
        // Login 1 (device A) via cookie + CSRF and issue two WS tickets (one to connect, one left unused).
        Cookie[] session1Cookies = loginWithCookie("alice", "StrongPass123!");
        String ticketForConnect1 = issueWsTicketViaCookie(session1Cookies[0], session1Cookies[1]);
        String preLogoutTicket1 = issueWsTicketViaCookie(session1Cookies[0], session1Cookies[1]);

        // Login 2 (device B, independent JWT jti) for the same user, plus Bob's independent session.
        String aliceToken2 = jwtService.generateToken(aliceId, "alice", alice.getTokenVersion());
        String bobToken = jwtService.generateToken(bobId, "bob", bob.getTokenVersion());
        String ticketForConnect2 = issueWsTicketViaBearer(aliceToken2);
        String bobTicket = issueWsTicketViaBearer(bobToken);

        WebSocketSession wsAlice1 = establishWsSession("sess-alice-dev1", ticketForConnect1);
        WebSocketSession wsAlice2 = establishWsSession("sess-alice-dev2", ticketForConnect2);
        WebSocketSession wsBob = establishWsSession("sess-bob-1", bobTicket);

        assertTrue(roomLockService.tryAcquireLock(roomId, "el-alice-1", "sess-alice-dev1", "alice", "c-a1"));
        assertTrue(roomLockService.tryAcquireLock(roomId, "el-alice-2", "sess-alice-dev2", "alice", "c-a2"));
        assertTrue(roomLockService.tryAcquireLock(roomId, "el-bob-1", "sess-bob-1", "bob", "c-b1"));
        roomPresenceService.addUser(roomId, "sess-alice-dev1", "alice", "c-a1");
        roomPresenceService.addUser(roomId, "sess-alice-dev2", "alice", "c-a2");
        roomPresenceService.addUser(roomId, "sess-bob-1", "bob", "c-b1");

        // Logout device A -> revokes JWT1's jti, closes sess-alice-dev1, invalidates preLogoutTicket1.
        mockMvc.perform(post("/api/auth/logout")
                        .cookie(session1Cookies[0], session1Cookies[1])
                        .header("X-XSRF-TOKEN", session1Cookies[1].getValue()))
                .andExpect(status().isOk());

        // Device A's WebSocket session is closed immediately and its lock + presence + registry entry are cleared.
        verify(wsAlice1).close(WebSocketEventListener.SESSION_REVOKED_CLOSE_STATUS);
        assertFalse(roomLockService.ownsLock(roomId, "el-alice-1", "sess-alice-dev1"));
        assertFalse(roomPresenceService.isSessionPresent(roomId, "sess-alice-dev1"));
        assertTrue(sessionRegistry.getSession("sess-alice-dev1").isEmpty());

        // Verify dev2 and Bob are completely unaffected!
        verify(wsAlice2, never()).close(any(CloseStatus.class));
        verify(wsBob, never()).close(any(CloseStatus.class));
        assertTrue(roomLockService.ownsLock(roomId, "el-alice-2", "sess-alice-dev2"));
        assertTrue(roomPresenceService.isSessionPresent(roomId, "sess-alice-dev2"));
        assertTrue(roomLockService.ownsLock(roomId, "el-bob-1", "sess-bob-1"));
        assertTrue(roomPresenceService.isSessionPresent(roomId, "sess-bob-1"));
        assertTrue(sessionRegistry.getSession("sess-alice-dev2").isPresent());
        assertTrue(sessionRegistry.getSession("sess-bob-1").isPresent());

        // Outstanding ticket issued before logout using revoked JWT1 must fail handshake.
        MockHttpServletRequest preLogoutWsReq = new MockHttpServletRequest("GET", "/ws");
        preLogoutWsReq.setParameter("ticket", preLogoutTicket1);
        assertFalse(handshakeInterceptor.beforeHandshake(
                new ServletServerHttpRequest(preLogoutWsReq),
                mock(ServerHttpResponse.class),
                mock(WebSocketHandler.class),
                new HashMap<>()
        ));

        // Revoked JWT1 cannot obtain a new WebSocket ticket.
        mockMvc.perform(post("/api/auth/ws-ticket")
                        .header("Authorization", "Bearer " + session1Cookies[0].getValue()))
                .andExpect(status().isUnauthorized());

        // Now increment Alice's tokenVersion -> invalidates device B's remaining session and stale ticket!
        String staleTicketBeforeVersionBump = issueWsTicketViaBearer(aliceToken2);
        long newVersion = jwtRevocationService.incrementTokenVersionAndInvalidateSessions(aliceId);
        assertEquals(1L, newVersion);

        verify(wsAlice2).close(WebSocketEventListener.SESSION_REVOKED_CLOSE_STATUS);
        assertFalse(roomLockService.ownsLock(roomId, "el-alice-2", "sess-alice-dev2"));
        assertFalse(roomPresenceService.isSessionPresent(roomId, "sess-alice-dev2"));
        assertTrue(sessionRegistry.getSession("sess-alice-dev2").isEmpty());
        assertFalse(attemptHandshake(staleTicketBeforeVersionBump));

        // Bob still unaffected.
        verify(wsBob, never()).close(any(CloseStatus.class));
        assertTrue(roomLockService.ownsLock(roomId, "el-bob-1", "sess-bob-1"));

        // Alice can connect again using a new token issued at the bumped tokenVersion.
        String aliceFreshToken = jwtService.generateToken(aliceId, "alice", alice.getTokenVersion());
        String freshTicket = issueWsTicketViaBearer(aliceFreshToken);
        String outstandingTicketBeforeDisable = issueWsTicketViaBearer(aliceFreshToken);
        WebSocketSession wsAliceFresh = establishWsSession("sess-alice-fresh", freshTicket);
        assertTrue(roomLockService.tryAcquireLock(roomId, "el-alice-fresh", "sess-alice-fresh", "alice", "c-a3"));
        roomPresenceService.addUser(roomId, "sess-alice-fresh", "alice", "c-a3");

        // Disabling Alice's account immediately closes all open sessions, clears locks/presence, and kills tickets.
        jwtRevocationService.disableAccount(aliceId);

        verify(wsAliceFresh).close(WebSocketEventListener.ACCOUNT_DISABLED_CLOSE_STATUS);
        assertFalse(roomLockService.ownsLock(roomId, "el-alice-fresh", "sess-alice-fresh"));
        assertFalse(roomPresenceService.isSessionPresent(roomId, "sess-alice-fresh"));
        assertTrue(sessionRegistry.getSession("sess-alice-fresh").isEmpty());
        assertFalse(attemptHandshake(outstandingTicketBeforeDisable));

        // Bob's session, presence, and lock continue working cleanly throughout.
        verify(wsBob, never()).close(any(CloseStatus.class));
        assertTrue(roomLockService.ownsLock(roomId, "el-bob-1", "sess-bob-1"));
        assertTrue(roomPresenceService.isSessionPresent(roomId, "sess-bob-1"));
        assertTrue(sessionRegistry.getSession("sess-bob-1").isPresent());
    }

    private Cookie[] loginWithCookie(String username, String password) throws Exception {
        MvcResult csrfRes = mockMvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andReturn();
        Cookie xsrfCookie = csrfRes.getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(xsrfCookie);

        MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        Cookie authCookie = loginRes.getResponse().getCookie("exacollab_auth");
        assertNotNull(authCookie);
        return new Cookie[]{authCookie, xsrfCookie};
    }

    private String issueWsTicketViaCookie(Cookie authCookie, Cookie xsrfCookie) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/ws-ticket")
                        .cookie(authCookie, xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue()))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(res.getResponse().getContentAsString(), "$.ticket");
    }

    private String issueWsTicketViaBearer(String jwtToken) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/ws-ticket")
                        .header("Authorization", "Bearer " + jwtToken))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(res.getResponse().getContentAsString(), "$.ticket");
    }

    private boolean attemptHandshake(String ticket) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/ws");
        req.setParameter("ticket", ticket);
        return handshakeInterceptor.beforeHandshake(
                new ServletServerHttpRequest(req),
                mock(ServerHttpResponse.class),
                mock(WebSocketHandler.class),
                new HashMap<>()
        );
    }

    private WebSocketSession establishWsSession(String sessionId, String ticket) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/ws");
        req.setParameter("ticket", ticket);
        Map<String, Object> attrs = new HashMap<>();
        assertTrue(handshakeInterceptor.beforeHandshake(
                new ServletServerHttpRequest(req),
                mock(ServerHttpResponse.class),
                mock(WebSocketHandler.class),
                attrs
        ));

        WebSocketSession wsSession = mock(WebSocketSession.class);
        when(wsSession.getId()).thenReturn(sessionId);
        when(wsSession.isOpen()).thenReturn(true);
        WebSocketHandler decorated = transportTracker.decorate(mock(WebSocketHandler.class));
        decorated.afterConnectionEstablished(wsSession);

        AuthenticatedUserPrincipal principal = (AuthenticatedUserPrincipal) attrs.get(WsAuthHandshakeInterceptor.ATTR_PRINCIPAL);
        StompHeaderAccessor connectHeaders = StompHeaderAccessor.create(StompCommand.CONNECT);
        connectHeaders.setSessionId(sessionId);
        connectHeaders.setUser(principal);
        connectHeaders.setSessionAttributes(attrs);
        Message<byte[]> connectMsg = MessageBuilder.createMessage(new byte[0], connectHeaders.getMessageHeaders());
        stompInterceptor.preSend(connectMsg, (m, t) -> true);

        sessionRegistry.authorizeRoom(sessionId, roomId);
        return wsSession;
    }
}

