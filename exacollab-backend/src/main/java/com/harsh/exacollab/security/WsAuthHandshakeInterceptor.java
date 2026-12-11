package com.harsh.exacollab.security;

import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;
import java.util.Optional;

@Component
public class WsAuthHandshakeInterceptor implements HandshakeInterceptor {

    public static final String ATTR_PRINCIPAL = "wsPrincipal";
    public static final String ATTR_CLIENT_ID = "wsClientId";

    private final WsTicketService wsTicketService;

    public WsAuthHandshakeInterceptor(WsTicketService wsTicketService) {
        this.wsTicketService = wsTicketService;
    }

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Map<String, Object> attributes) {

        String ticketParam = null;
        if (request instanceof ServletServerHttpRequest servletRequest) {
            ticketParam = servletRequest.getServletRequest().getParameter("ticket");
        }

        Optional<WsTicketService.WsTicket> consumed = wsTicketService.consumeTicket(ticketParam);
        if (consumed.isEmpty()) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }

        WsTicketService.WsTicket ticket = consumed.get();
        attributes.put(ATTR_PRINCIPAL, new AuthenticatedUserPrincipal(ticket.userId(), ticket.username()));
        attributes.put(ATTR_CLIENT_ID, ticket.clientId());
        return true;
    }

    @Override
    public void afterHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Exception exception) {
    }
}

