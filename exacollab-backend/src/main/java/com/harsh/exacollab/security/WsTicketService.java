package com.harsh.exacollab.security;

import com.harsh.exacollab.exception.RateLimitExceededException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class WsTicketService {

    private static final int DEFAULT_MAX_PENDING_TICKETS = 5000;

    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, WsTicket> tickets = new ConcurrentHashMap<>();
    private final Object issueLock = new Object();
    private final long ticketTtlSeconds;
    private final int maxPendingTickets;

    public WsTicketService(long ticketTtlSeconds) {
        this(ticketTtlSeconds, DEFAULT_MAX_PENDING_TICKETS);
    }

    @Autowired
    public WsTicketService(
            @Value("${app.ws.ticket-ttl-seconds:30}") long ticketTtlSeconds,
            @Value("${app.ws.max-pending-tickets:5000}") int maxPendingTickets) {
        this.ticketTtlSeconds = Math.max(1L, ticketTtlSeconds);
        this.maxPendingTickets = Math.max(1, maxPendingTickets);
    }

    public WsTicket issueTicket(UUID userId, String username) {
        return issueTicket(userId, username, null, 0L);
    }

    public WsTicket issueTicket(UUID userId, String username, String tokenJti, long tokenVersion) {
        if (userId == null) {
            throw new IllegalArgumentException("User ID is required for WebSocket ticket");
        }

        synchronized (issueLock) {
            purgeExpired();
            if (tickets.size() >= maxPendingTickets) {
                throw new RateLimitExceededException(
                        "Too many pending WebSocket tickets; please retry shortly.",
                        Math.min(5L, ticketTtlSeconds)
                );
            }

            byte[] randomBytes = new byte[32];
            secureRandom.nextBytes(randomBytes);
            String ticketToken = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
            String clientId = UUID.randomUUID().toString();
            Instant expiresAt = Instant.now().plusSeconds(ticketTtlSeconds);
            String normalizedJti = (tokenJti != null && !tokenJti.isBlank()) ? tokenJti : null;

            WsTicket wsTicket = new WsTicket(
                    ticketToken,
                    userId,
                    username,
                    clientId,
                    normalizedJti,
                    Math.max(0L, tokenVersion),
                    expiresAt
            );
            tickets.put(ticketToken, wsTicket);
            return wsTicket;
        }
    }

    public int revokeTicketsByJti(String tokenJti) {
        if (tokenJti == null || tokenJti.isBlank()) {
            return 0;
        }
        synchronized (issueLock) {
            int before = tickets.size();
            tickets.entrySet().removeIf(entry -> tokenJti.equals(entry.getValue().tokenJti()));
            return Math.max(0, before - tickets.size());
        }
    }

    public int revokeTicketsForUser(UUID userId) {
        if (userId == null) {
            return 0;
        }
        synchronized (issueLock) {
            int before = tickets.size();
            tickets.entrySet().removeIf(entry -> userId.equals(entry.getValue().userId()));
            return Math.max(0, before - tickets.size());
        }
    }

    public int revokeTicketsForUserBeforeVersion(UUID userId, long minimumTokenVersion) {
        if (userId == null) {
            return 0;
        }
        synchronized (issueLock) {
            int before = tickets.size();
            tickets.entrySet().removeIf(entry -> userId.equals(entry.getValue().userId())
                    && entry.getValue().tokenVersion() < minimumTokenVersion);
            return Math.max(0, before - tickets.size());
        }
    }

    /** Atomically consumes a single-use WebSocket handshake ticket. */
    public Optional<WsTicket> consumeTicket(String ticketToken) {
        if (ticketToken == null || ticketToken.isBlank()) {
            return Optional.empty();
        }
        WsTicket ticket = tickets.remove(ticketToken);
        if (ticket == null || Instant.now().isAfter(ticket.expiresAt())) {
            return Optional.empty();
        }
        return Optional.of(ticket);
    }

    public long getTicketTtlSeconds() {
        return ticketTtlSeconds;
    }

    public int getMaxPendingTickets() {
        return maxPendingTickets;
    }

    public int getPendingTicketCount() {
        return tickets.size();
    }

    public int purgeExpiredTickets() {
        synchronized (issueLock) {
            return purgeExpired();
        }
    }

    private int purgeExpired() {
        Instant now = Instant.now();
        int before = tickets.size();
        tickets.entrySet().removeIf(entry -> now.isAfter(entry.getValue().expiresAt()));
        return Math.max(0, before - tickets.size());
    }

    public record WsTicket(
            String ticket,
            UUID userId,
            String username,
            String clientId,
            String tokenJti,
            long tokenVersion,
            Instant expiresAt) {
    }
}
