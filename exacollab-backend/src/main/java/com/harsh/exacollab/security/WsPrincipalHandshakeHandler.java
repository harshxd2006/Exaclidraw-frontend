package com.harsh.exacollab.security;

import org.springframework.http.server.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.support.DefaultHandshakeHandler;

import java.security.Principal;
import java.util.Map;

@Component
public class WsPrincipalHandshakeHandler extends DefaultHandshakeHandler {

    @Override
    protected Principal determineUser(
            ServerHttpRequest request,
            WebSocketHandler wsHandler,
            Map<String, Object> attributes) {
        Object principal = attributes.get(WsAuthHandshakeInterceptor.ATTR_PRINCIPAL);
        if (principal instanceof AuthenticatedUserPrincipal userPrincipal) {
            return userPrincipal;
        }
        return null;
    }
}

