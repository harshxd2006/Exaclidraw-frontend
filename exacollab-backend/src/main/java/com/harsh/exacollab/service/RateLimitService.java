package com.harsh.exacollab.service;

import com.harsh.exacollab.exception.RateLimitExceededException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, bounded-memory fixed-window rate limiter with configurable thresholds.
 */
@Service
public class RateLimitService {

    private static final int MAX_TRACKED_BUCKETS = 50_000;

    private final Map<String, WindowBucket> buckets = new ConcurrentHashMap<>();

    private final boolean enabled;
    private final boolean trustProxyHeaders;

    private final int loginMaxRequests;
    private final int loginAccountMaxRequests;
    private final long loginWindowSeconds;

    private final int registerMaxRequests;
    private final long registerWindowSeconds;

    private final int wsTicketMaxRequests;
    private final long wsTicketWindowSeconds;

    private final int inviteCreateMaxRequests;
    private final long inviteCreateWindowSeconds;

    private final int inviteAcceptMaxRequests;
    private final long inviteAcceptWindowSeconds;

    private final int drawingSaveMaxRequests;
    private final long drawingSaveWindowSeconds;

    private final int wsDeltaMaxRequests;
    private final long wsDeltaWindowSeconds;

    public RateLimitService() {
        this(
                true, false,
                10, 15, 60,
                10, 300,
                20, 60,
                20, 60,
                15, 60,
                30, 60,
                120, 10
        );
    }

    @Autowired
    public RateLimitService(
            @Value("${app.rate-limit.enabled:true}") boolean enabled,
            @Value("${app.rate-limit.trust-proxy-headers:false}") boolean trustProxyHeaders,
            @Value("${app.rate-limit.login.max-requests:10}") int loginMaxRequests,
            @Value("${app.rate-limit.login.account-max-requests:15}") int loginAccountMaxRequests,
            @Value("${app.rate-limit.login.window-seconds:60}") long loginWindowSeconds,
            @Value("${app.rate-limit.register.max-requests:10}") int registerMaxRequests,
            @Value("${app.rate-limit.register.window-seconds:300}") long registerWindowSeconds,
            @Value("${app.rate-limit.ws-ticket.max-requests:20}") int wsTicketMaxRequests,
            @Value("${app.rate-limit.ws-ticket.window-seconds:60}") long wsTicketWindowSeconds,
            @Value("${app.rate-limit.invite-create.max-requests:20}") int inviteCreateMaxRequests,
            @Value("${app.rate-limit.invite-create.window-seconds:60}") long inviteCreateWindowSeconds,
            @Value("${app.rate-limit.invite-accept.max-requests:15}") int inviteAcceptMaxRequests,
            @Value("${app.rate-limit.invite-accept.window-seconds:60}") long inviteAcceptWindowSeconds,
            @Value("${app.rate-limit.drawing-save.max-requests:30}") int drawingSaveMaxRequests,
            @Value("${app.rate-limit.drawing-save.window-seconds:60}") long drawingSaveWindowSeconds,
            @Value("${app.rate-limit.ws-delta.max-requests:120}") int wsDeltaMaxRequests,
            @Value("${app.rate-limit.ws-delta.window-seconds:10}") long wsDeltaWindowSeconds) {
        this.enabled = enabled;
        this.trustProxyHeaders = trustProxyHeaders;
        this.loginMaxRequests = Math.max(1, loginMaxRequests);
        this.loginAccountMaxRequests = Math.max(1, loginAccountMaxRequests);
        this.loginWindowSeconds = Math.max(1L, loginWindowSeconds);
        this.registerMaxRequests = Math.max(1, registerMaxRequests);
        this.registerWindowSeconds = Math.max(1L, registerWindowSeconds);
        this.wsTicketMaxRequests = Math.max(1, wsTicketMaxRequests);
        this.wsTicketWindowSeconds = Math.max(1L, wsTicketWindowSeconds);
        this.inviteCreateMaxRequests = Math.max(1, inviteCreateMaxRequests);
        this.inviteCreateWindowSeconds = Math.max(1L, inviteCreateWindowSeconds);
        this.inviteAcceptMaxRequests = Math.max(1, inviteAcceptMaxRequests);
        this.inviteAcceptWindowSeconds = Math.max(1L, inviteAcceptWindowSeconds);
        this.drawingSaveMaxRequests = Math.max(1, drawingSaveMaxRequests);
        this.drawingSaveWindowSeconds = Math.max(1L, drawingSaveWindowSeconds);
        this.wsDeltaMaxRequests = Math.max(1, wsDeltaMaxRequests);
        this.wsDeltaWindowSeconds = Math.max(1L, wsDeltaWindowSeconds);
    }

    public void checkLogin(HttpServletRequest request, String usernameLower) {
        String ip = resolveClientIp(request);
        enforce("login:ip:" + ip, loginMaxRequests, loginWindowSeconds,
                "Too many login attempts from this address. Please try again later.");
        if (usernameLower != null && !usernameLower.isBlank()) {
            enforce("login:acct:" + usernameLower, loginAccountMaxRequests, loginWindowSeconds,
                    "Too many login attempts for this account. Please try again later.");
        }
    }

    public void checkRegister(HttpServletRequest request) {
        String ip = resolveClientIp(request);
        enforce("register:ip:" + ip, registerMaxRequests, registerWindowSeconds,
                "Too many registration attempts. Please try again later.");
    }

    public void checkWsTicket(UUID userId, HttpServletRequest request) {
        String ip = resolveClientIp(request);
        enforce("ws-ticket:user:" + userId, wsTicketMaxRequests, wsTicketWindowSeconds,
                "Too many WebSocket ticket requests. Please try again shortly.");
        enforce("ws-ticket:ip:" + ip, wsTicketMaxRequests * 2, wsTicketWindowSeconds,
                "Too many WebSocket ticket requests from this address.");
    }

    public void checkInviteCreate(UUID userId) {
        enforce("invite-create:user:" + userId, inviteCreateMaxRequests, inviteCreateWindowSeconds,
                "Too many invitations created. Please wait before creating more.");
    }

    public void checkInviteAccept(UUID userId, HttpServletRequest request) {
        String ip = resolveClientIp(request);
        enforce("invite-accept:user:" + userId, inviteAcceptMaxRequests, inviteAcceptWindowSeconds,
                "Too many invitation redemption attempts. Please try again later.");
        enforce("invite-accept:ip:" + ip, inviteAcceptMaxRequests * 2, inviteAcceptWindowSeconds,
                "Too many invitation redemption attempts from this address.");
    }

    public void checkDrawingSave(UUID userId) {
        enforce("drawing-save:user:" + userId, drawingSaveMaxRequests, drawingSaveWindowSeconds,
                "Too many drawing save requests. Please slow down slightly.");
    }

    public void checkWsDrawingDelta(String sessionId, UUID userId) {
        if (!tryConsume("ws-delta:sess:" + sessionId, wsDeltaMaxRequests, wsDeltaWindowSeconds)
                || !tryConsume("ws-delta:user:" + userId, wsDeltaMaxRequests * 2, wsDeltaWindowSeconds)) {
            throw new IllegalArgumentException("Drawing update rate limit exceeded");
        }
    }

    public String resolveClientIp(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        if (trustProxyHeaders) {
            String forwardedFor = request.getHeader("X-Forwarded-For");
            if (forwardedFor != null && !forwardedFor.isBlank()) {
                int commaIdx = forwardedFor.indexOf(',');
                String firstIp = (commaIdx > 0 ? forwardedFor.substring(0, commaIdx) : forwardedFor).trim();
                if (!firstIp.isEmpty() && firstIp.length() <= 64) {
                    return firstIp;
                }
            }
        }
        String remoteAddr = request.getRemoteAddr();
        return (remoteAddr != null && !remoteAddr.isBlank()) ? remoteAddr : "unknown";
    }

    private void enforce(String key, int maxRequests, long windowSeconds, String errorMessage) {
        if (!tryConsume(key, maxRequests, windowSeconds)) {
            throw new RateLimitExceededException(errorMessage, windowSeconds);
        }
    }

    public boolean tryConsume(String key, int maxRequests, long windowSeconds) {
        if (!enabled) {
            return true;
        }

        long nowMs = System.currentTimeMillis();
        long windowMs = windowSeconds * 1000L;

        if (buckets.size() >= MAX_TRACKED_BUCKETS && !buckets.containsKey(key)) {
            buckets.entrySet().removeIf(entry -> nowMs - entry.getValue().lastSeenMs > windowMs * 2L);
            if (buckets.size() >= MAX_TRACKED_BUCKETS) {
                buckets.clear();
            }
        }

        WindowBucket bucket = buckets.computeIfAbsent(key, ignored -> new WindowBucket(nowMs));
        return bucket.tryAcquire(nowMs, windowMs, maxRequests);
    }

    private static final class WindowBucket {
        private long windowStartMs;
        private volatile long lastSeenMs;
        private int count;

        private WindowBucket(long nowMs) {
            this.windowStartMs = nowMs;
            this.lastSeenMs = nowMs;
            this.count = 0;
        }

        private synchronized boolean tryAcquire(long nowMs, long windowMs, int maxRequests) {
            this.lastSeenMs = nowMs;
            if (nowMs - windowStartMs >= windowMs) {
                windowStartMs = nowMs;
                count = 1;
                return true;
            }
            if (count >= maxRequests) {
                return false;
            }
            count++;
            return true;
        }
    }
}

