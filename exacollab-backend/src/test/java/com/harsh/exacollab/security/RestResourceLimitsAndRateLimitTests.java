package com.harsh.exacollab.security;

import com.harsh.exacollab.config.CorsConfig;
import com.harsh.exacollab.config.RequestSizeLimitFilter;
import com.harsh.exacollab.config.SecurityConfig;
import com.harsh.exacollab.controller.AuthController;
import com.harsh.exacollab.controller.DrawingController;
import com.harsh.exacollab.controller.RoomController;
import com.harsh.exacollab.entity.Drawing;
import com.harsh.exacollab.entity.Room;
import com.harsh.exacollab.entity.RoomInvite;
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
import com.harsh.exacollab.service.DrawingService;
import com.harsh.exacollab.service.JwtRevocationService;
import com.harsh.exacollab.service.RateLimitService;
import com.harsh.exacollab.service.RoomAuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {AuthController.class, DrawingController.class, RoomController.class})
@Import({
        SecurityConfig.class,
        CorsConfig.class,
        RequestSizeLimitFilter.class,
        JwtService.class,
        JwtRevocationService.class,
        WsTicketService.class,
        WsSessionRegistry.class,
        DrawingService.class,
        RateLimitService.class,
        RoomAuthorizationService.class
})
@TestPropertySource(properties = {
        "app.jwt.secret=test-jwt-secret-key-at-least-32-bytes-long-1234",
        "app.cors.allowed-origins=http://localhost:3000",
        "app.limits.max-request-bytes=2048",
        "app.drawing.max-request-bytes=1536",
        "app.drawing.max-scene-bytes=1024",
        "app.drawing.max-elements=3",
        "app.rate-limit.enabled=true",
        "app.rate-limit.trust-proxy-headers=false",
        "app.rate-limit.login.max-requests=2",
        "app.rate-limit.login.account-max-requests=2",
        "app.rate-limit.login.window-seconds=60",
        "app.rate-limit.register.max-requests=2",
        "app.rate-limit.register.window-seconds=60",
        "app.rate-limit.ws-ticket.max-requests=2",
        "app.rate-limit.ws-ticket.window-seconds=60",
        "app.rate-limit.invite-create.max-requests=2",
        "app.rate-limit.invite-create.window-seconds=60",
        "app.rate-limit.invite-accept.max-requests=2",
        "app.rate-limit.invite-accept.window-seconds=60",
        "app.rate-limit.drawing-save.max-requests=5",
        "app.rate-limit.drawing-save.window-seconds=60"
})
class RestResourceLimitsAndRateLimitTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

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

    private UUID aliceId;
    private UUID bobId;
    private String aliceToken;
    private String bobToken;

    @BeforeEach
    void setUp() {
        aliceId = UUID.randomUUID();
        bobId = UUID.randomUUID();
        aliceToken = jwtService.generateToken(aliceId, "alice");
        bobToken = jwtService.generateToken(bobId, "bob");

        User aliceUser = new User();
        aliceUser.setId(aliceId);
        aliceUser.setUsername("alice");
        User bobUser = new User();
        bobUser.setId(bobId);
        bobUser.setUsername("bob");
        when(userRepository.findById(aliceId)).thenReturn(Optional.of(aliceUser));
        when(userRepository.findById(bobId)).thenReturn(Optional.of(bobUser));
    }

    @Test
    void rejectsOversizedDrawingBodyAndExcessElementCountWith413() throws Exception {
        when(drawingRepository.save(any(Drawing.class))).thenAnswer(inv -> inv.getArgument(0));

        // 1. Raw body > app.drawing.max-request-bytes (1536) -> HTTP 413 from RequestSizeLimitFilter.
        String oversizedBody = "{\"title\":\"Big\",\"sceneData\":{\"elements\":[],\"pad\":\"" + "a".repeat(2000) + "\"}}";
        mockMvc.perform(post("/api/drawings")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversizedBody))
                .andExpect(status().is(413));

        // 2. Excess elements (> 3) within raw byte limit -> HTTP 413 from DrawingService.
        String el = "{\"id\":\"e%d\",\"type\":\"rectangle\",\"x\":1,\"y\":2,\"width\":3,\"height\":4,\"version\":1}";
        String excessElementsBody = "{\"title\":\"Many\",\"sceneData\":{\"elements\":["
                + String.format(el, 1) + ","
                + String.format(el, 2) + ","
                + String.format(el, 3) + ","
                + String.format(el, 4)
                + "]}}";
        mockMvc.perform(post("/api/drawings")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(excessElementsBody))
                .andExpect(status().is(413));
    }

    @Test
    void enforcesLoginRateLimitAndIgnoresSpoofedForwardedForHeader() throws Exception {
        User alice = new User();
        alice.setId(aliceId);
        alice.setUsername("alice");
        alice.setPasswordHash(passwordEncoder.encode("StrongPass123!"));
        when(userRepository.findByUsernameLower("alice")).thenReturn(Optional.of(alice));

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .with(req -> {
                                req.setRemoteAddr("10.0.0.10");
                                return req;
                            })
                            .header("X-Forwarded-For", "203.0.113." + (i + 1))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"alice\",\"password\":\"WrongPass!\"}"))
                    .andExpect(status().isUnauthorized());
        }

        // 3rd attempt even with different X-Forwarded-For is blocked with 429!
        mockMvc.perform(post("/api/auth/login")
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.10");
                            return req;
                        })
                        .header("X-Forwarded-For", "203.0.113.99")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"StrongPass123!\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.error").isNotEmpty());
    }

    @Test
    void enforcesInviteCreationRedemptionAndWsTicketRateLimits() throws Exception {
        String roomId = "room-rate-limit";
        Room room = new Room();
        room.setId(roomId);
        room.setName("Rate Limited Room");
        room.setOwnerId(aliceId);

        RoomMember ownerMember = new RoomMember();
        ownerMember.setRoomId(roomId);
        ownerMember.setUserId(aliceId);
        ownerMember.setRole(RoomRole.OWNER);

        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, aliceId)).thenReturn(Optional.of(ownerMember));
        when(roomInviteRepository.save(any(RoomInvite.class))).thenAnswer(inv -> inv.getArgument(0));
        when(roomInviteRepository.findByTokenHashForUpdate(anyString())).thenReturn(Optional.empty());

        // Invite creation: 2 allowed, 3rd returns 429.
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/rooms/" + roomId + "/invites")
                            .header("Authorization", "Bearer " + aliceToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isCreated());
        }
        mockMvc.perform(post("/api/rooms/" + roomId + "/invites")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isTooManyRequests());

        // Invite redemption: 2 failed attempts return 403 Forbidden, 3rd returns 429 Too Many Requests.
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/rooms/invites/accept")
                            .header("Authorization", "Bearer " + bobToken)
                            .with(req -> {
                                req.setRemoteAddr("10.0.0.20");
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"roomId\":\"" + roomId + "\",\"inviteToken\":\"invalid-token-12345\"}"))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(post("/api/rooms/invites/accept")
                        .header("Authorization", "Bearer " + bobToken)
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.20");
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomId\":\"" + roomId + "\",\"inviteToken\":\"invalid-token-12345\"}"))
                .andExpect(status().isTooManyRequests());

        // WS ticket creation: 2 allowed, 3rd returns 429.
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/auth/ws-ticket")
                            .header("Authorization", "Bearer " + bobToken)
                            .with(req -> {
                                req.setRemoteAddr("10.0.0.21");
                                return req;
                            }))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(post("/api/auth/ws-ticket")
                        .header("Authorization", "Bearer " + bobToken)
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.21");
                            return req;
                        }))
                .andExpect(status().isTooManyRequests());

        // Registration: 2 allowed, 3rd returns 429 Too Many Requests.
        when(userRepository.existsByUsernameLower(anyString())).thenReturn(true);
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/auth/register")
                            .with(req -> {
                                req.setRemoteAddr("10.0.0.22");
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"newuser_" + i + "\",\"password\":\"StrongPass123!\"}"))
                    .andExpect(status().isConflict());
        }
        mockMvc.perform(post("/api/auth/register")
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.22");
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"newuser_9\",\"password\":\"StrongPass123!\"}"))
                .andExpect(status().isTooManyRequests());
    }
}

