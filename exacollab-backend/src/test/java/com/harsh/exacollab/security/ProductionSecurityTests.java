package com.harsh.exacollab.security;

import com.harsh.exacollab.config.CorsConfig;
import com.harsh.exacollab.config.RequestSizeLimitFilter;
import com.harsh.exacollab.config.SecurityConfig;
import com.harsh.exacollab.controller.AuthController;
import com.harsh.exacollab.controller.DrawingController;
import com.harsh.exacollab.controller.HelloController;
import com.harsh.exacollab.controller.RoomController;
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
import jakarta.servlet.http.Cookie;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ProductionSecurityTests {

    @Test
    void missingOrWeakJwtSecretFailsStartupInProductionMode() {
        assertThrows(IllegalStateException.class,
                () -> new JwtService("", 86400L, true, true, null));
        assertThrows(IllegalStateException.class,
                () -> new JwtService("too-short", 86400L, true, true, null));
        assertThrows(IllegalStateException.class,
                () -> new JwtService("changeme-changeme-changeme-changeme-01", 86400L, true, true, null));
        assertThrows(IllegalStateException.class,
                () -> new JwtService("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", 86400L, true, true, null));

        // Local development fallback still succeeds when not in production/HTTPS mode.
        assertDoesNotThrow(() -> new JwtService("", 86400L));
        assertDoesNotThrow(() -> new JwtService("prod-strong-random-key-with-high-entropy-9f8e7d6c5b4a", 86400L, true, true, null));
    }

    @Test
    void corsRejectsWildcardHttpAndLocalhostInProductionMode() {
        assertThrows(IllegalStateException.class,
                () -> new CorsConfig("*", false, false, null));
        assertThrows(IllegalStateException.class,
                () -> new CorsConfig("http://app.example.com", true, true, null));
        assertThrows(IllegalStateException.class,
                () -> new CorsConfig("https://localhost:3000", true, true, null));
        assertThrows(IllegalStateException.class,
                () -> new CorsConfig("", true, true, null));

        CorsConfig prodCors = new CorsConfig("https://app.example.com", true, true, null);
        assertEquals(1, prodCors.getAllowedOrigins().size());
        assertEquals("https://app.example.com", prodCors.getAllowedOrigins().get(0));
    }

    @WebMvcTest(controllers = {AuthController.class, DrawingController.class, RoomController.class, HelloController.class})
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
    @ActiveProfiles("prod")
    @TestPropertySource(properties = {
            "app.security.production-mode=true",
            "app.security.require-https=true",
            "app.dev.endpoints-enabled=false",
            "app.jwt.secret=prod-grade-hmac-secret-with-32plus-bytes-entropy-2026!",
            "app.cors.allowed-origins=https://app.example.com",
            "app.auth.cookie.same-site=Lax"
    })
    static class ProductionHttpAndCookieCsrfMvcTests {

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

        @Test
        void enforcesHttpsRejectsSpoofedHeadersEmitsHstsAndSecuresCookiesWithCsrf() throws Exception {
            UUID aliceId = UUID.randomUUID();
            User alice = new User();
            alice.setId(aliceId);
            alice.setUsername("alice");
            alice.setPasswordHash(passwordEncoder.encode("StrongPass123!"));
            when(userRepository.findByUsernameLower("alice")).thenReturn(Optional.of(alice));
            when(userRepository.findById(aliceId)).thenReturn(Optional.of(alice));

            // 1. Plain HTTP rejected in production.
            mockMvc.perform(get("/api/drawings"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("HTTPS is required"));

            // 2. Arbitrary X-Forwarded-Proto header from untrusted client does not bypass HTTPS check.
            mockMvc.perform(get("/api/drawings")
                            .header("X-Forwarded-Proto", "https"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("HTTPS is required"));

            // 3. Invalid CORS origin rejected even over HTTPS.
            mockMvc.perform(options("/api/auth/me")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", "https://evil.example.org")
                            .header("Access-Control-Request-Method", "GET"))
                    .andExpect(status().isForbidden());

            // 4. Dev HelloController disabled in prod profile.
            mockMvc.perform(get("/api/hello")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            }))
                    .andExpect(status().isUnauthorized()); // Not in permitAll and controller bean excluded in prod.

            // 5. Fetch CSRF token over valid HTTPS + explicit CORS origin.
            MvcResult csrfResult = mockMvc.perform(get("/api/auth/csrf")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .header("Origin", "https://app.example.com"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Strict-Transport-Security", Matchers.containsString("max-age=31536000")))
                    .andExpect(header().string("Access-Control-Allow-Origin", "https://app.example.com"))
                    .andExpect(header().string("Access-Control-Allow-Credentials", "true"))
                    .andReturn();

            Cookie xsrfCookie = csrfResult.getResponse().getCookie("XSRF-TOKEN");
            assertNotNull(xsrfCookie);
            String xsrfToken = xsrfCookie.getValue();

            // 6. HTTPS login issues HttpOnly, Secure, SameSite=Lax cookie and omits raw JWT from JSON.
            MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .cookie(xsrfCookie)
                            .header("X-XSRF-TOKEN", xsrfToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"alice\",\"password\":\"StrongPass123!\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.token").doesNotExist())
                    .andExpect(jsonPath("$.user.username").value("alice"))
                    .andReturn();

            String setCookieHeader = String.join("\n", loginResult.getResponse().getHeaders(HttpHeaders.SET_COOKIE));
            assertTrue(setCookieHeader.contains("exacollab_auth="));
            assertTrue(setCookieHeader.contains("HttpOnly"));
            assertTrue(setCookieHeader.contains("Secure"));
            assertTrue(setCookieHeader.contains("SameSite=Lax"));

            Cookie authCookie = loginResult.getResponse().getCookie("exacollab_auth");
            assertNotNull(authCookie);

            // 7. Cookie-authenticated mutating request WITHOUT X-XSRF-TOKEN is blocked (403 CSRF).
            mockMvc.perform(post("/api/auth/ws-ticket")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .cookie(authCookie, xsrfCookie))
                    .andExpect(status().isForbidden());

            // 8. Cookie-authenticated request WITH valid X-XSRF-TOKEN succeeds and issues WS ticket.
            mockMvc.perform(post("/api/auth/ws-ticket")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .cookie(authCookie, xsrfCookie)
                            .header("X-XSRF-TOKEN", xsrfToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ticket").isNotEmpty())
                    .andExpect(jsonPath("$.clientId").isNotEmpty());

            // 9. Authorized authenticated /api/hello returns 404 (disabled in prod, not active controller).
            mockMvc.perform(get("/api/hello")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .cookie(authCookie))
                    .andExpect(status().isNotFound());

            // 10. Logout clears auth cookie.
            MvcResult logoutResult = mockMvc.perform(post("/api/auth/logout")
                            .with(req -> {
                                req.setSecure(true);
                                return req;
                            })
                            .cookie(authCookie, xsrfCookie)
                            .header("X-XSRF-TOKEN", xsrfToken))
                    .andExpect(status().isOk())
                    .andReturn();
            String logoutSetCookie = String.join("\n", logoutResult.getResponse().getHeaders(HttpHeaders.SET_COOKIE));
            assertTrue(logoutSetCookie.contains("Max-Age=0"));
        }
    }
}

