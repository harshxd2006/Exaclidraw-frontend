package com.harsh.exacollab.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks active WebSocketSession instances by session ID so evicted room members
 * can have their underlying WebSocket connection closed immediately.
 */
@Component
public class WsTransportSessionTracker implements WebSocketHandlerDecoratorFactory {

    private static final Logger log = LoggerFactory.getLogger(WsTransportSessionTracker.class);

    private final Map<String, WebSocketSession> activeSessions = new ConcurrentHashMap<>();

    @Override
    public WebSocketHandler decorate(WebSocketHandler handler) {
        return new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                activeSessions.put(session.getId(), session);
                super.afterConnectionEstablished(session);
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus closeStatus) throws Exception {
                activeSessions.remove(session.getId(), session);
                super.afterConnectionClosed(session, closeStatus);
            }
        };
    }

    public void closeSession(String sessionId, CloseStatus status) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        WebSocketSession session = activeSessions.remove(sessionId);
        if (session != null && session.isOpen()) {
            try {
                session.close(status);
            } catch (IOException ex) {
                log.warn("[WS] Failed to close evicted session {}: {}", sessionId, ex.getMessage());
            }
        }
    }
}

