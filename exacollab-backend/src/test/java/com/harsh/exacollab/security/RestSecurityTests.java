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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
        "app.cors.allowed-origins=http://localhost:3000"
})
class RestSecurityTests {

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
    private UUID aliceDrawingId;
    private Drawing aliceDrawing;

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

        aliceDrawingId = UUID.randomUUID();
        aliceDrawing = new Drawing();
        aliceDrawing.setOwnerId(aliceId);
        aliceDrawing.setTitle("Alice Private Architecture");
        aliceDrawing.setSceneData(Map.of("elements", List.of()));
    }

    @Test
    void unauthenticatedRequestsAreRejected() throws Exception {
        mockMvc.perform(get("/api/drawings"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/drawings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Hack\",\"sceneData\":{}}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/drawings/" + aliceDrawingId))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/auth/ws-ticket"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/rooms"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void userCannotReadUpdateOrDeleteAnotherUsersDrawing() throws Exception {
        when(drawingRepository.findById(aliceDrawingId)).thenReturn(Optional.of(aliceDrawing));
        when(drawingRepository.findByOwnerId(bobId)).thenReturn(List.of());

        mockMvc.perform(get("/api/drawings")
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(get("/api/drawings/" + aliceDrawingId)
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/drawings/" + aliceDrawingId)
                        .header("Authorization", "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Overwritten\",\"sceneData\":{\"elements\":[]}}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/drawings/" + aliceDrawingId)
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isForbidden());

        verify(drawingRepository, never()).save(any());
        verify(drawingRepository, never()).deleteById(any());
    }

    @Test
    void ownerCanReadAndCreateOwnDrawings() throws Exception {
        when(drawingRepository.findById(aliceDrawingId)).thenReturn(Optional.of(aliceDrawing));
        when(drawingRepository.save(any(Drawing.class))).thenAnswer(inv -> inv.getArgument(0));

        mockMvc.perform(get("/api/drawings/" + aliceDrawingId)
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Alice Private Architecture"));

        mockMvc.perform(post("/api/drawings")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"New Diagram\",\"sceneData\":{\"elements\":[]}}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ownerId").value(aliceId.toString()));
    }

    @Test
    void nonMemberCannotAccessPrivateRoomOrCreateInvites() throws Exception {
        String roomId = "room-private-123";
        Room room = new Room();
        room.setId(roomId);
        room.setName("Secret Board");
        room.setOwnerId(aliceId);
        room.setPrivate(true);

        RoomMember aliceMember = new RoomMember();
        aliceMember.setRoomId(roomId);
        aliceMember.setUserId(aliceId);
        aliceMember.setRole(RoomRole.OWNER);

        when(roomMemberRepository.findByRoomIdAndUserId(roomId, bobId)).thenReturn(Optional.empty());
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, aliceId)).thenReturn(Optional.of(aliceMember));
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));

        mockMvc.perform(get("/api/rooms/" + roomId)
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/rooms/" + roomId + "/invites")
                        .header("Authorization", "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/rooms/" + roomId)
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("OWNER"));
    }

    @Test
    void loginRejectsWrongPasswordAndIssuesWsTicketForAuthenticatedUser() throws Exception {
        User alice = new User();
        alice.setId(aliceId);
        alice.setUsername("alice");
        alice.setPasswordHash(passwordEncoder.encode("StrongPass123!"));

        when(userRepository.findByUsernameLower("alice")).thenReturn(Optional.of(alice));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"WrongPass!\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/auth/ws-ticket")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket").isNotEmpty())
                .andExpect(jsonPath("$.clientId").isNotEmpty())
                .andExpect(jsonPath("$.user.username").value("alice"));
    }

    @Test
    void onlyOwnerCanManageMembersAndChangeRolesWhileOwnerCannotBeRemoved() throws Exception {
        String roomId = "room-members-test";
        UUID kunalId = bobId;
        UUID test1Id = UUID.randomUUID();
        String kunalToken = bobToken;

        Room room = new Room();
        room.setId(roomId);
        room.setName("Design Room");
        room.setOwnerId(aliceId);
        room.setPrivate(true);

        RoomMember ownerMember = new RoomMember();
        ownerMember.setRoomId(roomId);
        ownerMember.setUserId(aliceId);
        ownerMember.setRole(RoomRole.OWNER);

        RoomMember kunalMember = new RoomMember();
        kunalMember.setRoomId(roomId);
        kunalMember.setUserId(kunalId);
        kunalMember.setRole(RoomRole.EDITOR);

        RoomMember test1Member = new RoomMember();
        test1Member.setRoomId(roomId);
        test1Member.setUserId(test1Id);
        test1Member.setRole(RoomRole.EDITOR);

        User aliceUser = new User();
        aliceUser.setId(aliceId);
        aliceUser.setUsername("harshxd25");

        User kunalUser = new User();
        kunalUser.setId(kunalId);
        kunalUser.setUsername("kunal18");

        User test1User = new User();
        test1User.setId(test1Id);
        test1User.setUsername("test1");

        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, aliceId)).thenReturn(Optional.of(ownerMember));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, kunalId)).thenReturn(Optional.of(kunalMember));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, test1Id)).thenReturn(Optional.of(test1Member));
        when(roomMemberRepository.existsByRoomIdAndUserId(roomId, test1Id)).thenReturn(true);
        when(roomMemberRepository.findByRoomId(roomId)).thenReturn(List.of(ownerMember, kunalMember, test1Member));
        when(userRepository.findById(aliceId)).thenReturn(Optional.of(aliceUser));
        when(userRepository.findById(kunalId)).thenReturn(Optional.of(kunalUser));
        when(userRepository.findById(test1Id)).thenReturn(Optional.of(test1User));

        // 1. Owner can list members.
        mockMvc.perform(get("/api/rooms/" + roomId + "/members")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));

        // 2. Editor cannot add, change role, or remove another member.
        mockMvc.perform(post("/api/rooms/" + roomId + "/members")
                        .header("Authorization", "Bearer " + kunalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"test1\",\"role\":\"EDITOR\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/rooms/" + roomId + "/members/" + test1Id)
                        .header("Authorization", "Bearer " + kunalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"VIEWER\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/rooms/" + roomId + "/members/" + test1Id)
                        .header("Authorization", "Bearer " + kunalToken))
                .andExpect(status().isForbidden());

        // 3. Owner cannot remove themselves.
        mockMvc.perform(delete("/api/rooms/" + roomId + "/members/" + aliceId)
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isBadRequest());

        // 4. Owner can change test1 role to VIEWER, and remove test1.
        mockMvc.perform(put("/api/rooms/" + roomId + "/members/" + test1Id)
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"VIEWER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("VIEWER"))
                .andExpect(jsonPath("$.username").value("test1"));

        mockMvc.perform(delete("/api/rooms/" + roomId + "/members/" + test1Id)
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent());

        verify(roomMemberRepository).deleteByRoomIdAndUserId(roomId, test1Id);
    }

    @Test
    void inviteCreationDefaultsToSingleUseAndOnlyOwnerCanListOrRevokeInvites() throws Exception {
        String roomId = "room-invites-http";
        UUID inviteId = UUID.randomUUID();

        RoomMember ownerMember = new RoomMember();
        ownerMember.setRoomId(roomId);
        ownerMember.setUserId(aliceId);
        ownerMember.setRole(RoomRole.OWNER);

        RoomMember editorMember = new RoomMember();
        editorMember.setRoomId(roomId);
        editorMember.setUserId(bobId);
        editorMember.setRole(RoomRole.EDITOR);

        RoomInvite storedInvite = new RoomInvite();
        storedInvite.setRoomId(roomId);
        storedInvite.setTokenHash("0123456789abcdef");
        storedInvite.setRole(RoomRole.EDITOR);
        storedInvite.setCreatedBy(aliceId);
        storedInvite.setExpiresAt(OffsetDateTime.now().plusHours(24));
        storedInvite.setMaxUses(1);
        storedInvite.setUseCount(0);
        storedInvite.setRevoked(false);

        when(roomMemberRepository.findByRoomIdAndUserId(roomId, aliceId)).thenReturn(Optional.of(ownerMember));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, bobId)).thenReturn(Optional.of(editorMember));
        when(roomInviteRepository.save(any(RoomInvite.class))).thenAnswer(inv -> inv.getArgument(0));
        when(roomInviteRepository.findByRoomIdOrderByCreatedAtDesc(roomId)).thenReturn(List.of(storedInvite));
        when(roomInviteRepository.findByIdAndRoomId(inviteId, roomId)).thenReturn(Optional.of(storedInvite));

        // Owner creates invite without specifying maxUses -> defaults to 1.
        mockMvc.perform(post("/api/rooms/" + roomId + "/invites")
                        .header("Authorization", "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.maxUses").value(1))
                .andExpect(jsonPath("$.token").isNotEmpty());

        // Editor cannot list or revoke invites.
        mockMvc.perform(get("/api/rooms/" + roomId + "/invites")
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/rooms/" + roomId + "/invites/" + inviteId)
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isForbidden());

        // Owner can list invites without exposing tokenHash or raw token.
        mockMvc.perform(get("/api/rooms/" + roomId + "/invites")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].maxUses").value(1))
                .andExpect(jsonPath("$[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$[0].tokenHash").doesNotExist())
                .andExpect(jsonPath("$[0].token").doesNotExist());

        // Owner can revoke invite cleanly.
        mockMvc.perform(delete("/api/rooms/" + roomId + "/invites/" + inviteId)
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));
    }
}
