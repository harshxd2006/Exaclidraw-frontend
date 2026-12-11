package com.harsh.exacollab.security;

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

    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, WsTicket> tickets = new ConcurrentHashMap<>();
    private final long ticketTtlSeconds;

    public WsTicketService(@Value("${app.ws.ticket-ttl-seconds:30}") long ticketTtlSeconds) {
        this.ticketTtlSeconds = ticketTtlSeconds;
    }

    public WsTicket issueTicket(UUID userId, String username) {
        purgeExpired();

        byte[] randomBytes = new byte[32];
        secureRandom.nextBytes(randomBytes);
        String ticketToken = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
        String clientId = UUID.randomUUID().toString();
        Instant expiresAt = Instant.now().plusSeconds(ticketTtlSeconds);

        WsTicket wsTicket = new WsTicket(ticketToken, userId, username, clientId, expiresAt);
        tickets.put(ticketToken, wsTicket);
        return wsTicket;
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

    private void purgeExpired() {
        Instant now = Instant.now();
        tickets.entrySet().removeIf(entry -> now.isAfter(entry.getValue().expiresAt()));
    }

    public record WsTicket(
            String ticket,
            UUID userId,
            String username,
            String clientId,
            Instant expiresAt) {
    }
}

