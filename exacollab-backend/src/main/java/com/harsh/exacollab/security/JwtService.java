package com.harsh.exacollab.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jose.proc.SecurityContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);

    private final JwtEncoder jwtEncoder;
    private final JwtDecoder jwtDecoder;
    private final long ttlSeconds;

    public JwtService(String configuredSecret, long ttlSeconds) {
        this(configuredSecret, ttlSeconds, false, false, null);
    }

    @Autowired
    public JwtService(
            @Value("${app.jwt.secret:}") String configuredSecret,
            @Value("${app.jwt.ttl-seconds:86400}") long ttlSeconds,
            @Value("${app.security.production-mode:false}") boolean productionMode,
            @Value("${app.security.require-https:false}") boolean requireHttps,
            Environment environment) {

        boolean prodProfile = environment != null && Arrays.stream(environment.getActiveProfiles())
                .anyMatch(p -> "prod".equalsIgnoreCase(p) || "production".equalsIgnoreCase(p));
        boolean strictProd = productionMode || requireHttps || prodProfile;

        SecretKey secretKey = resolveSecretKey(configuredSecret, strictProd);
        this.jwtEncoder = new NimbusJwtEncoder(new ImmutableSecret<SecurityContext>(secretKey));
        this.jwtDecoder = NimbusJwtDecoder.withSecretKey(secretKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        this.ttlSeconds = ttlSeconds;
    }

    private static SecretKey resolveSecretKey(String configuredSecret, boolean strictProduction) {
        byte[] keyBytes;
        if (configuredSecret == null || configuredSecret.isBlank()) {
            if (strictProduction) {
                throw new IllegalStateException("JWT_SECRET must be configured when running in production or require-https mode.");
            }
            log.warn("JWT_SECRET environment variable is not set; generating ephemeral HS256 key (tokens will not survive restart).");
            keyBytes = new byte[32];
            new SecureRandom().nextBytes(keyBytes);
        } else {
            String trimmed = configuredSecret.trim();
            keyBytes = trimmed.getBytes(StandardCharsets.UTF_8);
            if (keyBytes.length < 32) {
                throw new IllegalStateException("JWT_SECRET must be at least 32 bytes long for HS256.");
            }
            if (strictProduction && isWeakSecret(trimmed, keyBytes)) {
                throw new IllegalStateException("JWT_SECRET is too weak or uses a placeholder value for production.");
            }
        }
        return new SecretKeySpec(keyBytes, "HmacSHA256");
    }

    private static boolean isWeakSecret(String secret, byte[] keyBytes) {
        String lower = secret.toLowerCase(Locale.ROOT);
        if ("secret".equals(lower) || "password".equals(lower) || "default".equals(lower)) {
            return true;
        }
        for (String marker : List.of("changeme", "change-me", "dev-secret", "your-256-bit-secret", "replace-this")) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        // Reject single-character or ultra-low-variety secrets (fewer than 8 distinct bytes)
        boolean[] seen = new boolean[256];
        int distinct = 0;
        for (byte b : keyBytes) {
            int idx = b & 0xFF;
            if (!seen[idx]) {
                seen[idx] = true;
                distinct++;
            }
        }
        return distinct < 8;
    }

    public JwtDecoder getJwtDecoder() {
        return jwtDecoder;
    }

    public String generateToken(UUID userId, String username) {
        return generateToken(userId, username, 0L);
    }

    public String generateToken(UUID userId, String username, long tokenVersion) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("exacollab")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(ttlSeconds))
                .id(UUID.randomUUID().toString())
                .subject(userId.toString())
                .claim("username", username)
                .claim("ver", Math.max(0L, tokenVersion))
                .build();

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    public String extractJti(Jwt jwt) {
        String jti = jwt.getId();
        if (jti == null || jti.isBlank()) {
            throw new IllegalArgumentException("JWT missing jti claim");
        }
        return jti;
    }

    public long extractTokenVersion(Jwt jwt) {
        Object verObj = jwt.getClaim("ver");
        if (!(verObj instanceof Number verNumber)) {
            throw new IllegalArgumentException("JWT missing token version claim");
        }
        return verNumber.longValue();
    }

    public AuthenticatedUserPrincipal parseUser(Jwt jwt) {
        UUID userId = UUID.fromString(jwt.getSubject());
        String username = jwt.getClaimAsString("username");
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("JWT missing username claim");
        }
        return new AuthenticatedUserPrincipal(userId, username);
    }
}

