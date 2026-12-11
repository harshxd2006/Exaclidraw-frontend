package com.harsh.exacollab.security;

import com.harsh.exacollab.config.CorsConfig;
import com.harsh.exacollab.config.RequestSizeLimitFilter;
import com.harsh.exacollab.config.SecurityConfig;
import com.harsh.exacollab.controller.AuthController;
import com.harsh.exacollab.controller.HelloController;
import com.harsh.exacollab.controller.RoomController;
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
import org.springframework.test.web.servlet.MvcResult;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DevArtifactAndEnumerationSecurityTests {

    @WebMvcTest(controllers = {AuthController.class, RoomController.class, HelloController.class})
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
    @TestPropertySource(properties = {
            "app.jwt.secret=test-jwt-secret-key-at-least-32-bytes-long-1234",
            "app.cors.allowed-origins=http://localhost:3000",
            "app.dev.endpoints-enabled=true",
            "app.security.production-mode=false",
            "app.security.require-https=false"
    })
    static class DevEnabledAndEnumerationMvcTests {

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

        private UUID ownerId;
        private UUID bobId;
        private UUID editorId;
        private UUID disabledId;
        private User owner;
        private User bob;
        private User disabledUser;
        private String ownerToken;
        private String editorToken;

        @BeforeEach
        void setUp() {
            ownerId = UUID.randomUUID();
            bobId = UUID.randomUUID();
            editorId = UUID.randomUUID();
            disabledId = UUID.randomUUID();

            owner = new User();
            owner.setId(ownerId);
            owner.setUsername("owner1");
            owner.setPasswordHash(passwordEncoder.encode("StrongPass123!"));

            bob = new User();
            bob.setId(bobId);
            bob.setUsername("bobcollab");
            bob.setPasswordHash(passwordEncoder.encode("StrongPass456!"));

            User editor = new User();
            editor.setId(editorId);
            editor.setUsername("editor1");
            editor.setPasswordHash(passwordEncoder.encode("StrongPass789!"));

            disabledUser = new User();
            disabledUser.setId(disabledId);
            disabledUser.setUsername("disableduser");
            disabledUser.setEnabled(false);

            ownerToken = jwtService.generateToken(ownerId, "owner1", 0L);
            editorToken = jwtService.generateToken(editorId, "editor1", 0L);

            when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));
            when(userRepository.findById(editorId)).thenReturn(Optional.of(editor));
            when(userRepository.findByUsernameLower("owner1")).thenReturn(Optional.of(owner));
            when(userRepository.findByUsernameLower("bobcollab")).thenReturn(Optional.of(bob));
            when(userRepository.findByUsernameLower("disableduser")).thenReturn(Optional.of(disabledUser));
        }

        @Test
        void devEndpointWorksWhenExplicitlyEnabledInDevelopmentWithoutLeakingDiagnostics() throws Exception {
            mockMvc.perform(get("/api/hello")
                            .header("Authorization", "Bearer " + ownerToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.message").value("Hello, Developer!"))
                    .andExpect(jsonPath("$.project").doesNotExist())
                    .andExpect(jsonPath("$.status").doesNotExist());
        }

        @Test
        void memberAddAndAuthEndpointsPreventUsernameEnumerationWhileAllowingValidMemberAdd() throws Exception {
            String roomId = "room-enum-check";

            Room room = new Room();
            room.setId(roomId);
            room.setName("Private Room");
            room.setOwnerId(ownerId);

            RoomMember ownerMember = new RoomMember();
            ownerMember.setRoomId(roomId);
            ownerMember.setUserId(ownerId);
            ownerMember.setRole(RoomRole.OWNER);

            RoomMember editorMember = new RoomMember();
            editorMember.setRoomId(roomId);
            editorMember.setUserId(editorId);
            editorMember.setRole(RoomRole.EDITOR);

            when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));
            when(roomMemberRepository.findByRoomIdAndUserId(roomId, ownerId)).thenReturn(Optional.of(ownerMember));
            when(roomMemberRepository.findByRoomIdAndUserId(roomId, editorId)).thenReturn(Optional.of(editorMember));
            when(roomMemberRepository.findByRoomIdAndUserId(roomId, bobId)).thenReturn(Optional.empty());
            when(roomMemberRepository.save(any(RoomMember.class))).thenAnswer(inv -> inv.getArgument(0));

            // 1. Nonexistent username and disabled username return identical generic 400 response.
            MvcResult missingResult = mockMvc.perform(post("/api/rooms/" + roomId + "/members")
                            .header("Authorization", "Bearer " + ownerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"ghost_nobody_999\",\"role\":\"EDITOR\"}"))
                    .andExpect(status().isBadRequest())
                    .andReturn();

            MvcResult disabledResult = mockMvc.perform(post("/api/rooms/" + roomId + "/members")
                            .header("Authorization", "Bearer " + ownerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"disableduser\",\"role\":\"EDITOR\"}"))
                    .andExpect(status().isBadRequest())
                    .andReturn();

            assertEquals(missingResult.getResponse().getContentAsString(),
                    disabledResult.getResponse().getContentAsString());
            assertFalse(missingResult.getResponse().getContentAsString().contains("User not found"));

            // 2. Non-owner gets identical 403 for both existing and nonexistent usernames.
            MvcResult nonOwnerExisting = mockMvc.perform(post("/api/rooms/" + roomId + "/members")
                            .header("Authorization", "Bearer " + editorToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"bobcollab\",\"role\":\"EDITOR\"}"))
                    .andExpect(status().isForbidden())
                    .andReturn();

            MvcResult nonOwnerMissing = mockMvc.perform(post("/api/rooms/" + roomId + "/members")
                            .header("Authorization", "Bearer " + editorToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"ghost_nobody_999\",\"role\":\"EDITOR\"}"))
                    .andExpect(status().isForbidden())
                    .andReturn();

            assertEquals(nonOwnerExisting.getResponse().getContentAsString(),
                    nonOwnerMissing.getResponse().getContentAsString());

            // 3. Normal valid member addition by owner still works cleanly.
            mockMvc.perform(post("/api/rooms/" + roomId + "/members")
                            .header("Authorization", "Bearer " + ownerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"bobcollab\",\"role\":\"EDITOR\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.userId").value(bobId.toString()))
                    .andExpect(jsonPath("$.username").value("bobcollab"))
                    .andExpect(jsonPath("$.role").value("EDITOR"));

            // 4. Login produces identical 401 message for missing username and wrong password.
            MvcResult unknownLogin = mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"nobody_12345\",\"password\":\"StrongPass123!\"}"))
                    .andExpect(status().isUnauthorized())
                    .andReturn();

            MvcResult wrongPassLogin = mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"owner1\",\"password\":\"WrongPass999!\"}"))
                    .andExpect(status().isUnauthorized())
                    .andReturn();

            assertEquals(unknownLogin.getResponse().getContentAsString(),
                    wrongPassLogin.getResponse().getContentAsString());

            // 5. Registration conflict uses generic error message.
            when(userRepository.existsByUsernameLower("owner1")).thenReturn(true);
            mockMvc.perform(post("/api/auth/register")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"owner1\",\"password\":\"StrongPass123!\"}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error").value("Unable to complete registration with those details"));
        }
    }

    @WebMvcTest(controllers = {AuthController.class, HelloController.class})
    @Import({
            SecurityConfig.class,
            CorsConfig.class,
            RequestSizeLimitFilter.class,
            JwtService.class,
            JwtRevocationService.class,
            WsTicketService.class,
            WsSessionRegistry.class,
            RateLimitService.class
    })
    @TestPropertySource(properties = {
            "app.jwt.secret=test-jwt-secret-key-at-least-32-bytes-long-1234",
            "app.cors.allowed-origins=https://app.example.com",
            "app.dev.endpoints-enabled=true",
            "app.security.production-mode=true",
            "app.security.require-https=false"
    })
    static class ProductionModeDisablesDevEndpointEvenWithoutProdProfileTests {

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private JwtService jwtService;

        @MockitoBean
        private UserRepository userRepository;

        @MockitoBean
        private RevokedTokenRepository revokedTokenRepository;

        @Test
        void devEndpointIsDisabledInProductionModeEvenWhenFlagTrue() throws Exception {
            UUID userId = UUID.randomUUID();
            User user = new User();
            user.setId(userId);
            user.setUsername("prodcheck");
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            String token = jwtService.generateToken(userId, "prodcheck", 0L);

            mockMvc.perform(get("/api/hello")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
        }
    }
}

