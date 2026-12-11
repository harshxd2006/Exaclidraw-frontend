package com.harsh.exacollab.security;

import com.harsh.exacollab.config.CorsConfig;
import com.harsh.exacollab.config.RequestSizeLimitFilter;
import com.harsh.exacollab.config.SecurityConfig;
import com.harsh.exacollab.controller.AuthController;
import com.harsh.exacollab.controller.DrawingController;
import com.harsh.exacollab.controller.RoomController;
import com.harsh.exacollab.entity.RevokedToken;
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
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jose.proc.SecurityContext;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
class JwtRevocationAndValidationTests {

    private static final String TEST_SECRET = "test-jwt-secret-key-at-least-32-bytes-long-1234";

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

    private final Map<String, RevokedToken> revokedStore = new ConcurrentHashMap<>();

    private UUID aliceId;
    private UUID bobId;
    private User alice;
    private User bob;
    private String aliceToken;
    private String bobToken;

    @BeforeEach
    void setUp() {
        revokedStore.clear();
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

        aliceToken = jwtService.generateToken(aliceId, "alice", alice.getTokenVersion());
        bobToken = jwtService.generateToken(bobId, "bob", bob.getTokenVersion());

        when(userRepository.findById(aliceId)).thenAnswer(inv -> Optional.ofNullable(alice));
        when(userRepository.findById(bobId)).thenAnswer(inv -> Optional.ofNullable(bob));
        when(userRepository.findByUsernameLower("alice")).thenAnswer(inv -> Optional.ofNullable(alice));

        when(revokedTokenRepository.existsById(anyString()))
                .thenAnswer(inv -> revokedStore.containsKey(inv.getArgument(0)));
        when(revokedTokenRepository.existsByJtiAndExpiresAtAfter(anyString(), any(Instant.class)))
                .thenAnswer(inv -> {
                    String jti = inv.getArgument(0);
                    Instant now = inv.getArgument(1);
                    RevokedToken entry = revokedStore.get(jti);
                    return entry != null && entry.getExpiresAt().isAfter(now);
                });
        when(revokedTokenRepository.save(any(RevokedToken.class)))
                .thenAnswer(inv -> {
                    RevokedToken rt = inv.getArgument(0);
                    revokedStore.put(rt.getJti(), rt);
                    return rt;
                });
        when(revokedTokenRepository.deleteByExpiresAtBefore(any(Instant.class)))
                .thenAnswer(inv -> {
                    Instant cutoff = inv.getArgument(0);
                    int before = revokedStore.size();
                    revokedStore.entrySet().removeIf(e -> e.getValue().getExpiresAt().isBefore(cutoff));
                    return before - revokedStore.size();
                });
    }

    @Test
    void validJwtAuthenticatesAndDerivesAuthoritativeDbIdentity() throws Exception {
        // JWT carries an outdated username claim, while DB holds authoritative username.
        String staleUsernameToken = jwtService.generateToken(aliceId, "spoofed_alias", 0L);

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + staleUsernameToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(aliceId.toString()))
                .andExpect(jsonPath("$.username").value("alice"));
    }

    @Test
    void tamperedSignatureAndExpiredJwtAreRejected() throws Exception {
        String[] parts = aliceToken.split("\\.");
        String tamperedSig = parts[2].substring(0, parts[2].length() - 2)
                + (parts[2].endsWith("AA") ? "BB" : "AA");
        String tamperedToken = parts[0] + "." + parts[1] + "." + tamperedSig;

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + tamperedToken))
                .andExpect(status().isUnauthorized());

        NimbusJwtEncoder expiredEncoder = new NimbusJwtEncoder(new ImmutableSecret<SecurityContext>(
                new SecretKeySpec(TEST_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256")
        ));
        Instant pastIssued = Instant.now().minusSeconds(300);
        Instant pastExpired = Instant.now().minusSeconds(120);
        JwtClaimsSet expiredClaims = JwtClaimsSet.builder()
                .issuer("exacollab")
                .issuedAt(pastIssued)
                .expiresAt(pastExpired)
                .id(UUID.randomUUID().toString())
                .subject(aliceId.toString())
                .claim("username", "alice")
                .claim("ver", 0L)
                .build();
        String expiredToken = expiredEncoder.encode(
                JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), expiredClaims)
        ).getTokenValue();

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + expiredToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void deletedAndDisabledUsersCannotAuthenticateWithExistingJwtOrLogin() throws Exception {
        // Deleted user rejected on both Bearer and Cookie auth.
        alice = null;
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/auth/me")
                        .cookie(new Cookie("exacollab_auth", aliceToken)))
                .andExpect(status().isUnauthorized());

        // Disabled user rejected on protected endpoints and cannot log in.
        User disabledUser = new User();
        disabledUser.setId(aliceId);
        disabledUser.setUsername("alice");
        disabledUser.setPasswordHash(passwordEncoder.encode("StrongPass123!"));
        disabledUser.setEnabled(false);
        disabledUser.setTokenVersion(0L);
        alice = disabledUser;

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/auth/me")
                        .cookie(new Cookie("exacollab_auth", aliceToken)))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"StrongPass123!\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("Account is disabled"));
    }

    @Test
    void logoutRevokesCopiedJwtServerSideWhileOtherValidUserContinuesWorking() throws Exception {
        MvcResult csrfResult = mockMvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andReturn();
        Cookie xsrfCookie = csrfResult.getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(xsrfCookie);
        String xsrfToken = xsrfCookie.getValue();

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .cookie(xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"StrongPass123!\"}"))
                .andExpect(status().isOk())
                .andReturn();

        Cookie authCookie = loginResult.getResponse().getCookie("exacollab_auth");
        assertNotNull(authCookie);
        String copiedRawJwt = authCookie.getValue();

        // Works before logout.
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + copiedRawJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice"));

        // Logout with HttpOnly cookie + CSRF revokes jti in persistent store.
        mockMvc.perform(post("/api/auth/logout")
                        .cookie(authCookie, xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("logged_out"));

        Jwt decoded = jwtService.getJwtDecoder().decode(copiedRawJwt);
        assertTrue(revokedStore.containsKey(decoded.getId()));

        // Replaying copied JWT via Authorization header or HttpOnly cookie fails with 401.
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + copiedRawJwt))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/auth/me")
                        .cookie(authCookie))
                .andExpect(status().isUnauthorized());

        // Bumping tokenVersion also invalidates other issued tokens for alice.
        alice.incrementTokenVersion();
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isUnauthorized());

        // Different valid user's token continues working unaffected.
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("bob"));
    }

    @Test
    void expiredRevocationEntriesAreCleanedUpSafely() {
        revokedStore.put("expired-jti", new RevokedToken(
                "expired-jti",
                aliceId,
                Instant.now().minusSeconds(60),
                Instant.now().minusSeconds(120)
        ));
        revokedStore.put("active-jti", new RevokedToken(
                "active-jti",
                aliceId,
                Instant.now().plusSeconds(3600),
                Instant.now()
        ));

        JwtRevocationService service = new JwtRevocationService(revokedTokenRepository);
        int deleted = service.cleanupExpiredTokens();

        assertTrue(deleted >= 1);
        assertFalse(revokedStore.containsKey("expired-jti"));
        assertTrue(revokedStore.containsKey("active-jti"));
    }
}

