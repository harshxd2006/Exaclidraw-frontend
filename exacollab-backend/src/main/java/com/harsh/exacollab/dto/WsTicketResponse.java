package com.harsh.exacollab.dto;

public record WsTicketResponse(
        String ticket,
        String clientId,
        long expiresInSeconds,
        UserResponse user) {
}

