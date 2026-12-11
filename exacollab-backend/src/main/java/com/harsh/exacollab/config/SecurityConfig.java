package com.harsh.exacollab.config;

import com.harsh.exacollab.entity.User;
import com.harsh.exacollab.repository.UserRepository;
import com.harsh.exacollab.security.AuthenticatedUserPrincipal;
import com.harsh.exacollab.security.JwtService;
import com.harsh.exacollab.service.JwtRevocationService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final JwtRevocationService jwtRevocationService;
    private final boolean requireHttps;
    private final String authCookieName;
    private final String cookieSameSite;
    private final String cookieDomain;

    @Autowired
    public SecurityConfig(
            JwtService jwtService,
            UserRepository userRepository,
            JwtRevocationService jwtRevocationService,
            @Value("${app.security.require-https:false}") boolean requireHttps,
            @Value("${app.auth.cookie.name:exacollab_auth}") String authCookieName,
            @Value("${app.auth.cookie.same-site:Lax}") String cookieSameSite,
            @Value("${app.auth.cookie.domain:}") String cookieDomain) {
        this.jwtService = jwtService;
        this.userRepository = userRepository;
        this.jwtRevocationService = jwtRevocationService;
        this.requireHttps = requireHttps;
        this.authCookieName = authCookieName;
        this.cookieSameSite = cookieSameSite;
        this.cookieDomain = cookieDomain;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public JwtDecoder jwtDecoder() {
        return jwtService.getJwtDecoder();
    }

    @Bean
    public BearerTokenResolver bearerTokenResolver() {
        // Strictly resolve Authorization headers here so OAuth2ResourceServer does not bypass CSRF on cookie requests.
        DefaultBearerTokenResolver headerResolver = new DefaultBearerTokenResolver();
        headerResolver.setAllowUriQueryParameter(false);
        headerResolver.setAllowFormEncodedBodyParameter(false);
        return headerResolver;
    }

    @Bean
    public org.springframework.security.web.csrf.CsrfTokenRepository csrfTokenRepository() {
        CookieCsrfTokenRepository delegateCsrfRepo = CookieCsrfTokenRepository.withHttpOnlyFalse();
        delegateCsrfRepo.setCookiePath("/");
        final boolean partitionedCrossSite = requireHttps && "None".equalsIgnoreCase(cookieSameSite);
        delegateCsrfRepo.setCookieCustomizer(cookie -> {
            cookie.httpOnly(false)
                    .secure(requireHttps)
                    .sameSite(cookieSameSite);
            if (cookieDomain != null && !cookieDomain.isBlank()) {
                cookie.domain(cookieDomain.trim());
            }
        });

        if (!partitionedCrossSite) {
            return delegateCsrfRepo;
        }

        return new org.springframework.security.web.csrf.CsrfTokenRepository() {
            @Override
            public CsrfToken generateToken(HttpServletRequest request) {
                return delegateCsrfRepo.generateToken(request);
            }

            @Override
            public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
                String tokenValue = token != null ? token.getToken() : "";
                org.springframework.http.ResponseCookie.ResponseCookieBuilder builder =
                        org.springframework.http.ResponseCookie.from("XSRF-TOKEN", tokenValue)
                                .httpOnly(false)
                                .secure(requireHttps)
                                .sameSite(cookieSameSite)
                                .partitioned(true)
                                .path("/")
                                .maxAge(token == null ? 0L : -1L);
                if (cookieDomain != null && !cookieDomain.isBlank()) {
                    builder.domain(cookieDomain.trim());
                }
                response.addHeader(HttpHeaders.SET_COOKIE, builder.build().toString());
            }

            @Override
            public CsrfToken loadToken(HttpServletRequest request) {
                String headerToken = request != null ? request.getHeader("X-XSRF-TOKEN") : null;
                if (headerToken != null && !headerToken.isBlank()) {
                    String trimmedHeader = headerToken.trim();
                    for (String val : resolveCookieValues(request, "XSRF-TOKEN")) {
                        if (val.equals(trimmedHeader)) {
                            return new org.springframework.security.web.csrf.DefaultCsrfToken(
                                    "X-XSRF-TOKEN", "_csrf", val
                            );
                        }
                    }
                }
                return delegateCsrfRepo.loadToken(request);
            }
        };
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        Converter<Jwt, AbstractAuthenticationToken> jwtAuthConverter = jwt -> {
            AuthenticatedUserPrincipal claimedUser;
            String jti;
            long tokenVersion;
            try {
                claimedUser = jwtService.parseUser(jwt);
                jti = jwtService.extractJti(jwt);
                tokenVersion = jwtService.extractTokenVersion(jwt);
            } catch (IllegalArgumentException ex) {
                throw new InvalidBearerTokenException(ex.getMessage(), ex);
            }

            if (jwtRevocationService.isRevoked(jti)) {
                throw new InvalidBearerTokenException("Token has been revoked");
            }

            User user = userRepository.findById(claimedUser.userId())
                    .orElseThrow(() -> new InvalidBearerTokenException("User account does not exist"));

            if (!user.isEnabled()) {
                throw new InvalidBearerTokenException("User account is disabled");
            }

            if (tokenVersion != user.getTokenVersion()) {
                throw new InvalidBearerTokenException("Token version invalidated");
            }

            // Always construct the authenticated principal from verified server-side DB state.
            AuthenticatedUserPrincipal verifiedPrincipal =
                    new AuthenticatedUserPrincipal(user.getId(), user.getUsername(), jti, tokenVersion);
            return new UsernamePasswordAuthenticationToken(
                    verifiedPrincipal,
                    jwt,
                    List.of(new SimpleGrantedAuthority("ROLE_USER"))
            );
        };

        org.springframework.security.web.csrf.CsrfTokenRepository csrfRepository = csrfTokenRepository();

        CsrfTokenRequestAttributeHandler requestHandler = new CsrfTokenRequestAttributeHandler();
        requestHandler.setCsrfRequestAttributeName(null);

        // Enforce CSRF protection on all state-changing requests authenticated via the browser auth cookie,
        // while allowing credential-based /api/auth/login and /api/auth/register (JSON + CORS preflight guarded)
        // so stale or pre-existing auth cookies cannot cause a 403 lockout.
        RequestMatcher csrfMatcher = request -> {
            if (!CsrfFilter.DEFAULT_CSRF_MATCHER.matches(request)) {
                return false;
            }
            String path = request.getRequestURI();
            if (path != null && (path.equals("/ws") || path.startsWith("/ws/")
                    || path.equals("/api/auth/login") || path.equals("/api/auth/register"))) {
                return false;
            }
            return resolveCookieValue(request, authCookieName) != null;
        };

        JwtDecoder decoder = jwtDecoder();
        BearerTokenResolver headerTokenResolver = bearerTokenResolver();

        http
                .cors(Customizer.withDefaults())
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfRepository)
                        .csrfTokenRequestHandler(requestHandler)
                        .requireCsrfProtectionMatcher(csrfMatcher)
                )
                .headers(headers -> {
                    if (requireHttps) {
                        headers.httpStrictTransportSecurity(hsts -> hsts
                                .includeSubDomains(true)
                                .maxAgeInSeconds(31536000)
                        );
                    } else {
                        headers.httpStrictTransportSecurity(hsts -> hsts.disable());
                    }
                })
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/csrf").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login", "/api/auth/logout").permitAll()
                        // Handshake authentication is enforced by WsAuthHandshakeInterceptor using one-time tickets.
                        .requestMatchers("/ws", "/ws/**").permitAll()
                        .anyRequest().authenticated()
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            response.getWriter().write("{\"error\":\"Authentication required\"}");
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            response.getWriter().write("{\"error\":\"Access denied\"}");
                        })
                )
                .oauth2ResourceServer(oauth2 -> oauth2
                        .bearerTokenResolver(headerTokenResolver)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthConverter))
                )
                .addFilterBefore(new HttpsEnforcementFilter(requireHttps), SecurityContextHolderFilter.class)
                .addFilterAfter(new CsrfCookieExposureFilter(), CsrfFilter.class)
                .addFilterBefore(
                        new CookieJwtAuthenticationFilter(
                                authCookieName,
                                requireHttps,
                                cookieSameSite,
                                cookieDomain,
                                headerTokenResolver,
                                decoder,
                                jwtAuthConverter
                        ),
                        BearerTokenAuthenticationFilter.class
                );

        return http.build();
    }

    private static String resolveCookieValue(HttpServletRequest request, String cookieName) {
        List<String> values = resolveCookieValues(request, cookieName);
        return values.isEmpty() ? null : values.get(0);
    }

    private static List<String> resolveCookieValues(HttpServletRequest request, String cookieName) {
        if (request == null || cookieName == null) {
            return List.of();
        }
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return List.of();
        }
        java.util.ArrayList<String> matches = new java.util.ArrayList<>();
        for (Cookie cookie : cookies) {
            if (cookieName.equals(cookie.getName())) {
                String value = cookie.getValue();
                if (value != null && !value.isBlank()) {
                    matches.add(value.trim());
                }
            }
        }
        return matches;
    }

    private static int countCookies(HttpServletRequest request, String cookieName) {
        if (request == null || cookieName == null || request.getCookies() == null) {
            return 0;
        }
        int count = 0;
        for (Cookie cookie : request.getCookies()) {
            if (cookieName.equals(cookie.getName())) {
                count++;
            }
        }
        return count;
    }

    private void expireLegacyUnpartitionedCookie(
            HttpServletResponse response,
            String name,
            String path,
            boolean httpOnly) {
        org.springframework.http.ResponseCookie.ResponseCookieBuilder builder =
                org.springframework.http.ResponseCookie.from(name, "")
                        .httpOnly(httpOnly)
                        .secure(requireHttps)
                        .sameSite(cookieSameSite)
                        .partitioned(false)
                        .path(path)
                        .maxAge(0L);
        if (cookieDomain != null && !cookieDomain.isBlank()) {
            builder.domain(cookieDomain.trim());
        }
        response.addHeader(HttpHeaders.SET_COOKIE, builder.build().toString());
    }

    private static final class CookieJwtAuthenticationFilter extends OncePerRequestFilter {
        private final String authCookieName;
        private final boolean requireHttps;
        private final String cookieSameSite;
        private final String cookieDomain;
        private final BearerTokenResolver headerTokenResolver;
        private final JwtDecoder jwtDecoder;
        private final Converter<Jwt, AbstractAuthenticationToken> jwtAuthConverter;

        private CookieJwtAuthenticationFilter(
                String authCookieName,
                boolean requireHttps,
                String cookieSameSite,
                String cookieDomain,
                BearerTokenResolver headerTokenResolver,
                JwtDecoder jwtDecoder,
                Converter<Jwt, AbstractAuthenticationToken> jwtAuthConverter) {
            this.authCookieName = authCookieName;
            this.requireHttps = requireHttps;
            this.cookieSameSite = cookieSameSite;
            this.cookieDomain = cookieDomain;
            this.headerTokenResolver = headerTokenResolver;
            this.jwtDecoder = jwtDecoder;
            this.jwtAuthConverter = jwtAuthConverter;
        }

        @Override
        protected void doFilterInternal(
                HttpServletRequest request,
                HttpServletResponse response,
                FilterChain filterChain) throws ServletException, IOException {
            Authentication existing = SecurityContextHolder.getContext().getAuthentication();
            if (existing == null && headerTokenResolver.resolve(request) == null) {
                List<String> cookieTokens = resolveCookieValues(request, authCookieName);
                if (!cookieTokens.isEmpty()) {
                    AbstractAuthenticationToken validAuth = null;
                    for (String cookieToken : cookieTokens) {
                        try {
                            Jwt jwt = jwtDecoder.decode(cookieToken);
                            AbstractAuthenticationToken auth = jwtAuthConverter.convert(jwt);
                            if (auth != null) {
                                validAuth = auth;
                                break;
                            }
                        } catch (JwtException | AuthenticationException | IllegalArgumentException ex) {
                            // Try next cookie in case a stale unpartitioned cookie shadowed a valid partitioned one.
                        }
                    }
                    if (validAuth != null) {
                        SecurityContextHolder.getContext().setAuthentication(validAuth);
                    } else {
                        SecurityContextHolder.clearContext();
                        expireAuthCookie(response);
                    }
                }
            }
            filterChain.doFilter(request, response);
        }

        private void expireAuthCookie(HttpServletResponse response) {
            org.springframework.http.ResponseCookie.ResponseCookieBuilder builder =
                    org.springframework.http.ResponseCookie.from(authCookieName, "")
                            .httpOnly(true)
                            .secure(requireHttps)
                            .sameSite(cookieSameSite)
                            .path("/api")
                            .maxAge(0L);
            if (requireHttps && "None".equalsIgnoreCase(cookieSameSite)) {
                builder.partitioned(true);
                org.springframework.http.ResponseCookie.ResponseCookieBuilder legacyBuilder =
                        org.springframework.http.ResponseCookie.from(authCookieName, "")
                                .httpOnly(true)
                                .secure(requireHttps)
                                .sameSite(cookieSameSite)
                                .partitioned(false)
                                .path("/api")
                                .maxAge(0L);
                if (cookieDomain != null && !cookieDomain.isBlank()) {
                    legacyBuilder.domain(cookieDomain.trim());
                }
                response.addHeader(HttpHeaders.SET_COOKIE, legacyBuilder.build().toString());
            }
            if (cookieDomain != null && !cookieDomain.isBlank()) {
                builder.domain(cookieDomain.trim());
            }
            response.addHeader(HttpHeaders.SET_COOKIE, builder.build().toString());
        }
    }

    private static final class HttpsEnforcementFilter extends OncePerRequestFilter {
        private final boolean requireHttps;

        private HttpsEnforcementFilter(boolean requireHttps) {
            this.requireHttps = requireHttps;
        }

        @Override
        protected void doFilterInternal(
                HttpServletRequest request,
                HttpServletResponse response,
                FilterChain filterChain) throws ServletException, IOException {
            if (requireHttps && !request.isSecure()) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                response.getWriter().write("{\"error\":\"HTTPS is required\"}");
                return;
            }
            filterChain.doFilter(request, response);
        }
    }

    private static final class CsrfCookieExposureFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(
                HttpServletRequest request,
                HttpServletResponse response,
                FilterChain filterChain) throws ServletException, IOException {
            CsrfToken csrfToken = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
            if (csrfToken != null) {
                String tokenValue = csrfToken.getToken();
                String path = request.getRequestURI();
                if (tokenValue != null && path != null && path.startsWith("/api/")) {
                    response.setHeader("X-XSRF-TOKEN", tokenValue);
                }
            }
            filterChain.doFilter(request, response);
        }
    }
}

