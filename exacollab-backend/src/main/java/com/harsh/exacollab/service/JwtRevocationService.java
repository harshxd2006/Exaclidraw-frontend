package com.harsh.exacollab.service;

import com.harsh.exacollab.entity.RevokedToken;
import com.harsh.exacollab.entity.User;
import com.harsh.exacollab.repository.RevokedTokenRepository;
import com.harsh.exacollab.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class JwtRevocationService {

    private static final long CLEANUP_INTERVAL_MS = 300_000L;

    private final RevokedTokenRepository revokedTokenRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final AtomicLong lastCleanupEpochMs = new AtomicLong(0L);

    public JwtRevocationService(RevokedTokenRepository revokedTokenRepository) {
        this(revokedTokenRepository, null, null);
    }

    @Autowired
    public JwtRevocationService(
            RevokedTokenRepository revokedTokenRepository,
            UserRepository userRepository,
            ApplicationEventPublisher eventPublisher) {
        this.revokedTokenRepository = revokedTokenRepository;
        this.userRepository = userRepository;
        this.eventPublisher = eventPublisher;
    }

    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return true;
        }
        return revokedTokenRepository.existsByJtiAndExpiresAtAfter(jti, Instant.now());
    }

    @Transactional
    public void revokeToken(Jwt jwt) {
        if (jwt == null) {
            return;
        }
        String jti = jwt.getId();
        String subject = jwt.getSubject();
        Instant expiresAt = jwt.getExpiresAt();
        Instant now = Instant.now();
        if (jti == null || jti.isBlank() || subject == null || subject.isBlank()) {
            return;
        }
        UUID userId;
        try {
            userId = UUID.fromString(subject);
        } catch (IllegalArgumentException ex) {
            return;
        }
        if (expiresAt == null || !expiresAt.isAfter(now)) {
            cleanupExpiredIfDue(now);
            publishInvalidation(WebSocketSessionInvalidationEvent.forTokenJti(userId, jti, "Token expired/logged out"));
            return;
        }
        if (!revokedTokenRepository.existsById(jti)) {
            revokedTokenRepository.save(new RevokedToken(jti, userId, expiresAt, now));
        }
        cleanupExpiredIfDue(now);
        publishInvalidation(WebSocketSessionInvalidationEvent.forTokenJti(userId, jti, "Token revoked on logout"));
    }

    @Transactional
    public void disableAccount(UUID userId) {
        if (userId == null) {
            return;
        }
        if (userRepository != null) {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new IllegalArgumentException("User not found"));
            if (user.isEnabled()) {
                user.setEnabled(false);
                userRepository.save(user);
            }
        }
        publishInvalidation(WebSocketSessionInvalidationEvent.forUser(userId, "Account disabled"));
    }

    @Transactional
    public void deleteAccount(UUID userId) {
        if (userId == null) {
            return;
        }
        if (userRepository != null) {
            userRepository.deleteById(userId);
        }
        publishInvalidation(WebSocketSessionInvalidationEvent.forUser(userId, "Account deleted"));
    }

    @Transactional
    public long incrementTokenVersionAndInvalidateSessions(UUID userId) {
        if (userId == null) {
            throw new IllegalArgumentException("User ID is required");
        }
        long newVersion = 1L;
        if (userRepository != null) {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new IllegalArgumentException("User not found"));
            newVersion = user.incrementTokenVersion();
            userRepository.save(user);
        }
        publishInvalidation(WebSocketSessionInvalidationEvent.forUserBeforeVersion(
                userId,
                newVersion,
                "Token version incremented"
        ));
        return newVersion;
    }

    @Scheduled(fixedDelay = CLEANUP_INTERVAL_MS)
    @Transactional
    public int cleanupExpiredTokens() {
        return revokedTokenRepository.deleteByExpiresAtBefore(Instant.now());
    }

    private void cleanupExpiredIfDue(Instant now) {
        long nowMs = now.toEpochMilli();
        long prev = lastCleanupEpochMs.get();
        if (nowMs - prev >= CLEANUP_INTERVAL_MS && lastCleanupAtCompareAndSet(prev, nowMs)) {
            revokedTokenRepository.deleteByExpiresAtBefore(now);
        }
    }

    private boolean lastCleanupAtCompareAndSet(long expected, long next) {
        return lastCleanupEpochMs.compareAndSet(expected, next);
    }

    private void publishInvalidation(WebSocketSessionInvalidationEvent event) {
        if (eventPublisher != null && event != null) {
            eventPublisher.publishEvent(event);
        }
    }
}
