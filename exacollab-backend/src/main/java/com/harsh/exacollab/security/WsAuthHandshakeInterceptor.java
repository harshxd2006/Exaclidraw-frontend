package com.harsh.exacollab.security;

import com.harsh.exacollab.entity.User;
import com.harsh.exacollab.repository.UserRepository;
import com.harsh.exacollab.service.JwtRevocationService;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final UserRepository userRepository;
    private final JwtRevocationService jwtRevocationService;

    public WsAuthHandshakeInterceptor(WsTicketService wsTicketService) {
        this(wsTicketService, null, null);
    }

    @Autowired
    public WsAuthHandshakeInterceptor(
            WsTicketService wsTicketService,
            UserRepository userRepository,
            JwtRevocationService jwtRevocationService) {
        this.wsTicketService = wsTicketService;
        this.userRepository = userRepository;
        this.jwtRevocationService = jwtRevocationService;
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

        if (jwtRevocationService != null
                && ticket.tokenJti() != null
                && jwtRevocationService.isRevoked(ticket.tokenJti())) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }

        String resolvedUsername = ticket.username();
        if (userRepository != null) {
            User user = userRepository.findById(ticket.userId()).orElse(null);
            if (user == null || !user.isEnabled() || user.getTokenVersion() != ticket.tokenVersion()) {
                response.setStatusCode(HttpStatus.UNAUTHORIZED);
                return false;
            }
            resolvedUsername = user.getUsername();
        }

        attributes.put(ATTR_PRINCIPAL, new AuthenticatedUserPrincipal(
                ticket.userId(),
                resolvedUsername,
                ticket.tokenJti(),
                ticket.tokenVersion()
        ));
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
