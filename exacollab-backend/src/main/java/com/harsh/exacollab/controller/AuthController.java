package com.harsh.exacollab.controller;

import com.harsh.exacollab.dto.AuthResponse;
import com.harsh.exacollab.dto.LoginRequest;
import com.harsh.exacollab.dto.RegisterRequest;
import com.harsh.exacollab.dto.UserResponse;
import com.harsh.exacollab.dto.WsTicketResponse;
import com.harsh.exacollab.entity.User;
import com.harsh.exacollab.repository.UserRepository;
import com.harsh.exacollab.security.AuthenticatedUserPrincipal;
import com.harsh.exacollab.security.JwtService;
import com.harsh.exacollab.security.SecurityUtils;
import com.harsh.exacollab.security.WsTicketService;
import com.harsh.exacollab.service.JwtRevocationService;
import com.harsh.exacollab.service.RateLimitService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final WsTicketService wsTicketService;
    private final JwtRevocationService jwtRevocationService;
    private final RateLimitService rateLimitService;
    private final CsrfTokenRepository csrfTokenRepository;
    private final String authCookieName;
    private final long jwtTtlSeconds;
    private final boolean requireHttps;
    private final String cookieSameSite;
    private final String cookieDomain;
    private final String dummyPasswordHash;

    @Autowired
    public AuthController(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            WsTicketService wsTicketService,
            JwtRevocationService jwtRevocationService,
            RateLimitService rateLimitService,
            CsrfTokenRepository csrfTokenRepository,
            @Value("${app.auth.cookie.name:exacollab_auth}") String authCookieName,
            @Value("${app.jwt.ttl-seconds:86400}") long jwtTtlSeconds,
            @Value("${app.security.require-https:false}") boolean requireHttps,
            @Value("${app.auth.cookie.same-site:Lax}") String cookieSameSite,
            @Value("${app.auth.cookie.domain:}") String cookieDomain) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.wsTicketService = wsTicketService;
        this.jwtRevocationService = jwtRevocationService;
        this.rateLimitService = rateLimitService;
        this.csrfTokenRepository = csrfTokenRepository;
        this.authCookieName = authCookieName;
        this.jwtTtlSeconds = jwtTtlSeconds;
        this.requireHttps = requireHttps;
        this.cookieSameSite = cookieSameSite;
        this.cookieDomain = cookieDomain;
        this.dummyPasswordHash = passwordEncoder.encode("exacollab-timing-guard-" + java.util.UUID.randomUUID());
    }

    @PostMapping("/register")
    public ResponseEntity<?> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        rateLimitService.checkRegister(httpRequest);
        String trimmedUsername = request.getUsername().trim();
        String usernameLower = trimmedUsername.toLowerCase(Locale.ROOT);

        if (userRepository.existsByUsernameLower(usernameLower)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "Unable to complete registration with those details"));
        }

        User user = new User();
        user.setUsername(trimmedUsername);
        user.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        User saved = userRepository.save(user);

        String token = jwtService.generateToken(saved.getId(), saved.getUsername(), saved.getTokenVersion());
        writeAuthCookie(httpResponse, token, jwtTtlSeconds);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new AuthResponse(null, new UserResponse(saved.getId(), saved.getUsername())));
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        String usernameLower = request.getUsername().trim().toLowerCase(Locale.ROOT);
        rateLimitService.checkLogin(httpRequest, usernameLower);
        User user = userRepository.findByUsernameLower(usernameLower).orElse(null);

        if (user == null) {
            // Perform dummy hash comparison to equalize timing for non-existent usernames.
            passwordEncoder.matches(request.getPassword(), dummyPasswordHash);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Invalid username or password"));
        }
        if (!passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Invalid username or password"));
        }
        if (!user.isEnabled()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Account is disabled"));
        }

        String token = jwtService.generateToken(user.getId(), user.getUsername(), user.getTokenVersion());
        writeAuthCookie(httpResponse, token, jwtTtlSeconds);
        return ResponseEntity.ok(new AuthResponse(null, new UserResponse(user.getId(), user.getUsername())));
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, String>> logout(
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        String rawToken = resolveRawJwt(httpRequest);
        if (rawToken != null) {
            try {
                Jwt jwt = jwtService.getJwtDecoder().decode(rawToken);
                jwtRevocationService.revokeToken(jwt);
            } catch (JwtException | IllegalArgumentException ignored) {
                // Already invalid or expired; still clear the cookie.
            }
        }
        writeAuthCookie(httpResponse, "", 0L);
        return ResponseEntity.ok(Map.of("status", "logged_out"));
    }

    private String resolveRawJwt(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String bearer = authHeader.substring(7).trim();
            if (!bearer.isEmpty()) {
                return bearer;
            }
        }
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (authCookieName.equals(cookie.getName())) {
                    String value = cookie.getValue();
                    if (value != null && !value.isBlank()) {
                        return value.trim();
                    }
                }
            }
        }
        return null;
    }

    @GetMapping("/csrf")
    public ResponseEntity<Map<String, String>> csrf(
            @RequestParam(defaultValue = "false") boolean refresh,
            CsrfToken csrfToken,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        CsrfToken activeToken = csrfToken;
        if (refresh || activeToken == null || activeToken.getToken() == null || activeToken.getToken().isBlank()) {
            activeToken = csrfTokenRepository.generateToken(httpRequest);
            csrfTokenRepository.saveToken(activeToken, httpRequest, httpResponse);
        }
        String token = activeToken != null ? activeToken.getToken() : "";
        if (!token.isEmpty()) {
            httpResponse.setHeader("X-XSRF-TOKEN", token);
        }
        return ResponseEntity.ok(Map.of("csrfToken", token));
    }

    @GetMapping("/me")
    public ResponseEntity<UserResponse> me(Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        return ResponseEntity.ok(new UserResponse(user.userId(), user.username()));
    }

    private void writeAuthCookie(HttpServletResponse response, String token, long maxAgeSeconds) {
        ResponseCookie.ResponseCookieBuilder builder = ResponseCookie.from(authCookieName, token)
                .httpOnly(true)
                .secure(requireHttps)
                .sameSite(cookieSameSite)
                .path("/api")
                .maxAge(maxAgeSeconds);
        if (requireHttps && "None".equalsIgnoreCase(cookieSameSite)) {
            builder.partitioned(true);
        }
        if (cookieDomain != null && !cookieDomain.isBlank()) {
            builder.domain(cookieDomain.trim());
        }
        response.addHeader(HttpHeaders.SET_COOKIE, builder.build().toString());
    }

    @PostMapping("/ws-ticket")
    public ResponseEntity<WsTicketResponse> issueWsTicket(
            Authentication authentication,
            HttpServletRequest httpRequest) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        rateLimitService.checkWsTicket(user.userId(), httpRequest);
        WsTicketService.WsTicket ticket = wsTicketService.issueTicket(
                user.userId(),
                user.username(),
                user.tokenJti(),
                user.tokenVersion()
        );
        return ResponseEntity.ok(new WsTicketResponse(
                ticket.ticket(),
                ticket.clientId(),
                wsTicketService.getTicketTtlSeconds(),
                new UserResponse(user.userId(), user.username())
        ));
    }
}

