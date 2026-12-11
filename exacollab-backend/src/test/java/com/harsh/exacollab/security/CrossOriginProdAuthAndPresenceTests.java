package com.harsh.exacollab.security;

import com.harsh.exacollab.config.CorsConfig;
import com.harsh.exacollab.config.RequestSizeLimitFilter;
import com.harsh.exacollab.config.SecurityConfig;
import com.harsh.exacollab.controller.AuthController;
import com.harsh.exacollab.controller.CollaborationController;
import com.harsh.exacollab.controller.RoomController;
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
import com.harsh.exacollab.service.RateLimitService;
import com.harsh.exacollab.service.RoomAuthorizationService;
import com.harsh.exacollab.service.RoomLockService;
import com.harsh.exacollab.service.RoomPresenceService;
import com.harsh.exacollab.service.RoomStateService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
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
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CrossOriginProdAuthAndPresenceTests {

    @WebMvcTest(controllers = {AuthController.class, RoomController.class})
    @Import({
            SecurityConfig.class,
            CorsConfig.class,
            RequestSizeLimitFilter.class,
            JwtService.class,
            JwtRevocationService.class,
            WsTicketService.class,
            WsSessionRegistry.class,
            RateLimitService.class,
            RoomAuthorizationService.class
    })
    @ActiveProfiles("prod")
    @TestPropertySource(properties = {
            "app.jwt.secret=prod-grade-hmac-secret-with-32plus-bytes-entropy-2026!",
            "app.cors.allowed-origins=https://exaclidraw-frontend.vercel.app/",
            "app.dev.endpoints-enabled=false"
    })
    static class ProductionCrossSiteCookieAndCsrfMvcTests {

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private PasswordEncoder passwordEncoder;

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

        private final Map<String, User> usersByLower = new ConcurrentHashMap<>();
        private final Map<UUID, User> usersById = new ConcurrentHashMap<>();
        private final Map<String, RevokedToken> revokedStore = new ConcurrentHashMap<>();

        @BeforeEach
        void setUp() {
            usersByLower.clear();
            usersById.clear();
            revokedStore.clear();

            when(userRepository.existsByUsernameLower(anyString()))
                    .thenAnswer(inv -> usersByLower.containsKey(inv.getArgument(0)));
            when(userRepository.findByUsernameLower(anyString()))
                    .thenAnswer(inv -> Optional.ofNullable(usersByLower.get(inv.getArgument(0))));
            when(userRepository.findById(any(UUID.class)))
                    .thenAnswer(inv -> Optional.ofNullable(usersById.get(inv.getArgument(0))));
            when(userRepository.save(any(User.class))).thenAnswer(inv -> {
                User u = inv.getArgument(0);
                if (u.getId() == null) {
                    u.setId(UUID.randomUUID());
                }
                usersByLower.put(u.getUsernameLower(), u);
                usersById.put(u.getId(), u);
                return u;
            });

            when(revokedTokenRepository.existsById(anyString()))
                    .thenAnswer(inv -> revokedStore.containsKey(inv.getArgument(0)));
            when(revokedTokenRepository.existsByJtiAndExpiresAtAfter(anyString(), any(Instant.class)))
                    .thenAnswer(inv -> {
                        RevokedToken rt = revokedStore.get((String) inv.getArgument(0));
                        return rt != null && rt.getExpiresAt().isAfter(inv.getArgument(1));
                    });
            when(revokedTokenRepository.save(any(RevokedToken.class))).thenAnswer(inv -> {
                RevokedToken rt = inv.getArgument(0);
                revokedStore.put(rt.getJti(), rt);
                return rt;
            });
        }

        @Test
        void prodCrossSiteRegisterLoginSessionRestoreAndWsTicketUseSameSiteNoneSecureCookies() throws Exception {
            String origin = "https://exaclidraw-frontend.vercel.app";

            // 1. Register new account with trailing slash normalized in CORS config.
            MvcResult regRes = mockMvc.perform(post("/api/auth/register")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"prod_user_1\",\"password\":\"StrongPass2026!\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(header().string("Access-Control-Allow-Origin", origin))
                    .andExpect(header().string("Access-Control-Allow-Credentials", "true"))
                    .andExpect(jsonPath("$.user.username").value("prod_user_1"))
                    .andReturn();

            String regCookies = String.join("\n", regRes.getResponse().getHeaders(HttpHeaders.SET_COOKIE));
            assertTrue(regCookies.contains("SameSite=None"));
            assertTrue(regCookies.contains("Secure"));
            assertTrue(regCookies.contains("HttpOnly"));
            assertTrue(regCookies.contains("Partitioned"));

            // 2. Fetch CSRF and verify XSRF-TOKEN ALSO uses SameSite=None; Secure; Partitioned for cross-site browser storage.
            MvcResult csrfRes = mockMvc.perform(get("/api/auth/csrf")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin))
                    .andExpect(status().isOk())
                    .andExpect(header().exists("X-XSRF-TOKEN"))
                    .andReturn();

            String csrfCookies = String.join("\n", csrfRes.getResponse().getHeaders(HttpHeaders.SET_COOKIE));
            assertTrue(csrfCookies.contains("XSRF-TOKEN="));
            assertTrue(csrfCookies.contains("SameSite=None"));
            assertTrue(csrfCookies.contains("Secure"));
            assertTrue(csrfCookies.contains("Partitioned"));

            Cookie xsrfCookie = csrfRes.getResponse().getCookie("XSRF-TOKEN");
            assertNotNull(xsrfCookie);
            String xsrfHeader = csrfRes.getResponse().getHeader("X-XSRF-TOKEN");
            assertNotNull(xsrfHeader);

            // 3. Login with exact same password -> succeeds and issues cross-site SameSite=None auth cookie.
            MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .cookie(xsrfCookie)
                            .header("X-XSRF-TOKEN", xsrfHeader)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"prod_user_1\",\"password\":\"StrongPass2026!\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.user.username").value("prod_user_1"))
                    .andReturn();

            Cookie authCookie = loginRes.getResponse().getCookie("exacollab_auth");
            assertNotNull(authCookie);
            String loginCookies = String.join("\n", loginRes.getResponse().getHeaders(HttpHeaders.SET_COOKIE));
            assertTrue(loginCookies.contains("SameSite=None"));
            assertTrue(loginCookies.contains("Secure"));
            assertTrue(loginCookies.contains("Partitioned"));

            // 3b. Stale or pre-existing auth cookie WITHOUT X-XSRF-TOKEN does NOT lock out /login or /register with 403,
            // while failed /api/auth/me expires the stale auth cookie automatically!
            Cookie staleCookie = new Cookie("exacollab_auth", "stale.invalid.jwt");
            MvcResult staleMe = mockMvc.perform(get("/api/auth/me")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .cookie(staleCookie))
                    .andExpect(status().isUnauthorized())
                    .andReturn();
            String staleMeCookies = String.join("\n", staleMe.getResponse().getHeaders(HttpHeaders.SET_COOKIE));
            assertTrue(staleMeCookies.contains("exacollab_auth="));
            assertTrue(staleMeCookies.contains("Max-Age=0"));

            mockMvc.perform(post("/api/auth/login")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .cookie(staleCookie)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"prod_user_1\",\"password\":\"StrongPass2026!\"}"))
                    .andExpect(status().isOk());

            mockMvc.perform(post("/api/auth/register")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .cookie(staleCookie)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"prod_user_2\",\"password\":\"StrongPass2026!\"}"))
                    .andExpect(status().isCreated());

            // 3c. Protected cookie-authenticated mutations STILL require valid CSRF (403 without header).
            mockMvc.perform(post("/api/auth/ws-ticket")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .cookie(authCookie, xsrfCookie))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("Access denied"));

            // 4. Simulated page refresh -> GET /api/auth/me persists session AND exposes X-XSRF-TOKEN header across /api/*.
            mockMvc.perform(get("/api/auth/me")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .cookie(authCookie))
                    .andExpect(status().isOk())
                    .andExpect(header().exists("X-XSRF-TOKEN"))
                    .andExpect(jsonPath("$.username").value("prod_user_1"));

            // 5. Protected mutating request POST /api/auth/ws-ticket succeeds cross-site with cookies + CSRF header.
            mockMvc.perform(post("/api/auth/ws-ticket")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .cookie(authCookie, xsrfCookie)
                            .header("X-XSRF-TOKEN", xsrfHeader))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ticket").isNotEmpty())
                    .andExpect(jsonPath("$.clientId").isNotEmpty())
                    .andExpect(jsonPath("$.user.username").value("prod_user_1"));

            // 6. Force-refreshing CSRF (?refresh=true) rotates XSRF-TOKEN, clears duplicate legacy cookie, and succeeds on ws-ticket.
            MvcResult refreshCsrfRes = mockMvc.perform(get("/api/auth/csrf")
                            .param("refresh", "true")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .cookie(new Cookie("XSRF-TOKEN", "old-unpartitioned-token"), xsrfCookie))
                    .andExpect(status().isOk())
                    .andExpect(header().exists("X-XSRF-TOKEN"))
                    .andReturn();

            String rotatedToken = refreshCsrfRes.getResponse().getHeader("X-XSRF-TOKEN");
            assertNotNull(rotatedToken);
            assertFalse(rotatedToken.equals(xsrfHeader));
            String refreshCookies = String.join("\n", refreshCsrfRes.getResponse().getHeaders(HttpHeaders.SET_COOKIE));
            assertTrue(refreshCookies.contains("XSRF-TOKEN=" + rotatedToken));
            assertTrue(refreshCookies.contains("Partitioned"));

            // Browser still sending an orphaned legacy cookie alongside valid partitioned cookies succeeds cleanly.
            mockMvc.perform(post("/api/auth/ws-ticket")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .cookie(
                                    staleCookie,
                                    authCookie,
                                    new Cookie("XSRF-TOKEN", "old-unpartitioned-token"),
                                    new Cookie("XSRF-TOKEN", rotatedToken)
                            )
                            .header("X-XSRF-TOKEN", rotatedToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ticket").isNotEmpty());

            // 7. Two rapid ws-ticket requests produce distinct single-use tickets.
            MvcResult ticketResA = mockMvc.perform(post("/api/auth/ws-ticket")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .cookie(authCookie, new Cookie("XSRF-TOKEN", rotatedToken))
                            .header("X-XSRF-TOKEN", rotatedToken))
                    .andExpect(status().isOk())
                    .andReturn();

            MvcResult ticketResB = mockMvc.perform(post("/api/auth/ws-ticket")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", origin)
                            .cookie(authCookie, new Cookie("XSRF-TOKEN", rotatedToken))
                            .header("X-XSRF-TOKEN", rotatedToken))
                    .andExpect(status().isOk())
                    .andReturn();

            String ticketA = com.jayway.jsonpath.JsonPath.read(ticketResA.getResponse().getContentAsString(), "$.ticket");
            String ticketB = com.jayway.jsonpath.JsonPath.read(ticketResB.getResponse().getContentAsString(), "$.ticket");
            assertFalse(ticketA.equals(ticketB));
        }
    }

    @Test
    void subscribePresencePreventsJoinRaceTracksMultipleUsersAndRemovesDisconnectedUsers() {
        String roomId = "room-presence-sync";
        UUID aliceId = UUID.randomUUID();
        UUID bobId = UUID.randomUUID();

        WsSessionRegistry sessionRegistry = new WsSessionRegistry();
        RoomAuthorizationService roomAuthorizationService = mock(RoomAuthorizationService.class);
        SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
        RoomLockService roomLockService = new RoomLockService(messagingTemplate);
        RoomPresenceService roomPresenceService = new RoomPresenceService(messagingTemplate);
        RoomStateService roomStateService = mock(RoomStateService.class);

        StompSecurityChannelInterceptor interceptor =
                new StompSecurityChannelInterceptor(sessionRegistry, roomAuthorizationService);
        CollaborationController controller = new CollaborationController(
                messagingTemplate,
                roomStateService,
                roomPresenceService,
                roomLockService,
                roomAuthorizationService,
                sessionRegistry
        );
        WebSocketEventListener eventListener = new WebSocketEventListener(
                roomPresenceService,
                roomLockService,
                sessionRegistry,
                new WsTransportSessionTracker()
        );

        AuthenticatedUserPrincipal alice = new AuthenticatedUserPrincipal(aliceId, "alice");
        AuthenticatedUserPrincipal bob = new AuthenticatedUserPrincipal(bobId, "bob");

        RoomMember aliceMember = new RoomMember();
        aliceMember.setRoomId(roomId);
        aliceMember.setUserId(aliceId);
        aliceMember.setRole(RoomRole.OWNER);

        RoomMember bobMember = new RoomMember();
        bobMember.setRoomId(roomId);
        bobMember.setUserId(bobId);
        bobMember.setRole(RoomRole.EDITOR);

        when(roomAuthorizationService.isMember(roomId, aliceId)).thenReturn(true);
        when(roomAuthorizationService.isMember(roomId, bobId)).thenReturn(true);
        when(roomAuthorizationService.requireMembership(roomId, aliceId)).thenReturn(aliceMember);
        when(roomAuthorizationService.requireMembership(roomId, bobId)).thenReturn(bobMember);

        sessionRegistry.registerSession("sess-a", aliceId, "alice", "client-a");
        sessionRegistry.registerSession("sess-b", bobId, "bob", "client-b");

        // Subscribing to /app/rooms/{roomId}/presence passes STOMP interceptor security!
        StompHeaderAccessor subPresenceHeaders = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        subPresenceHeaders.setSessionId("sess-a");
        subPresenceHeaders.setUser(alice);
        subPresenceHeaders.setDestination("/app/rooms/" + roomId + "/presence");
        Message<byte[]> subPresenceMsg = MessageBuilder.createMessage(new byte[0], subPresenceHeaders.getMessageHeaders());
        interceptor.preSend(subPresenceMsg, mock(MessageChannel.class));

        // Even before /join runs, subscribing to presence registers Alice and returns ["alice"] directly.
        List<String> initialPresence = controller.subscribeRoomPresence(roomId, "sess-a", alice);
        assertEquals(List.of("alice"), initialPresence);

        // Bob connects and subscribes/joins -> both Alice and Bob appear online.
        sessionRegistry.authorizeRoom("sess-b", roomId);
        controller.joinRoom(roomId, "sess-b", bob);
        List<String> bothOnline = controller.subscribeRoomPresence(roomId, "sess-a", alice);
        assertTrue(bothOnline.contains("alice"));
        assertTrue(bothOnline.contains("bob"));
        assertEquals(2, bothOnline.size());

        // Bob disconnects -> Bob disappears from presence while Alice remains online.
        StompHeaderAccessor disconnectHeaders = StompHeaderAccessor.create(StompCommand.DISCONNECT);
        disconnectHeaders.setSessionId("sess-b");
        Message<byte[]> disconnectMsg = MessageBuilder.createMessage(new byte[0], disconnectHeaders.getMessageHeaders());
        eventListener.handleDisconnect(new SessionDisconnectEvent(this, disconnectMsg, "sess-b", CloseStatus.NORMAL));

        List<String> afterDisconnect = roomPresenceService.getUsernamesInRoom(roomId);
        assertEquals(List.of("alice"), afterDisconnect);
        assertFalse(afterDisconnect.contains("bob"));
    }
}
