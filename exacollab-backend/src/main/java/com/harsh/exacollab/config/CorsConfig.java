package com.harsh.exacollab.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

@Configuration
public class CorsConfig {

    private final List<String> allowedOrigins;

    public CorsConfig(String origins) {
        this(origins, false, false, null);
    }

    @Autowired
    public CorsConfig(
            @Value("${app.cors.allowed-origins:http://localhost:3000}") String origins,
            @Value("${app.security.production-mode:false}") boolean productionMode,
            @Value("${app.security.require-https:false}") boolean requireHttps,
            Environment environment) {
        boolean prodProfile = environment != null && Arrays.stream(environment.getActiveProfiles())
                .anyMatch(p -> "prod".equalsIgnoreCase(p) || "production".equalsIgnoreCase(p));
        boolean strictProd = productionMode || requireHttps || prodProfile;

        List<String> parsed = Arrays.stream((origins == null ? "" : origins).split(","))
                .map(String::trim)
                .map(s -> s.replaceAll("/+$", ""))
                .filter(s -> !s.isBlank())
                .toList();

        validateOrigins(parsed, strictProd);
        this.allowedOrigins = parsed;
    }

    private static void validateOrigins(List<String> origins, boolean strictProd) {
        if (origins.isEmpty()) {
            throw new IllegalStateException("app.cors.allowed-origins must specify at least one explicit origin.");
        }
        for (String origin : origins) {
            if (origin.contains("*")) {
                throw new IllegalStateException("Wildcard CORS origins are not allowed with credentials: " + origin);
            }
            URI uri;
            try {
                uri = URI.create(origin);
            } catch (IllegalArgumentException ex) {
                throw new IllegalStateException("Invalid CORS origin URI: " + origin, ex);
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if ((!"http".equals(scheme) && !"https".equals(scheme)) || host.isBlank()) {
                throw new IllegalStateException("CORS origin must use http or https with a valid host: " + origin);
            }
            if (strictProd) {
                if (!"https".equals(scheme)) {
                    throw new IllegalStateException("Production CORS origin must use https: " + origin);
                }
                if ("localhost".equals(host) || "127.0.0.1".equals(host) || "::1".equals(host)) {
                    throw new IllegalStateException("Localhost CORS origin is not allowed in production: " + origin);
                }
            }
        }
    }

    public List<String> getAllowedOrigins() {
        return allowedOrigins;
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(allowedOrigins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-XSRF-TOKEN"));
        config.setExposedHeaders(List.of("X-XSRF-TOKEN", "Retry-After"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }
}
