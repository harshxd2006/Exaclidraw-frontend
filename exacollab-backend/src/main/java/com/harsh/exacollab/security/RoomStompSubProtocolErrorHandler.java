package com.harsh.exacollab.security;

import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.StompSubProtocolErrorHandler;

import java.util.HashSet;
import java.util.Set;

/**
 * Sanitizes STOMP error frames sent to clients so internal channel wrapper messages
 * (e.g. "Failed to send message to ExecutorSubscribableChannel[clientInboundChannel]")
 * are replaced with structured permission/validation codes.
 */
@Component
public class RoomStompSubProtocolErrorHandler extends StompSubProtocolErrorHandler {

    @Override
    protected Message<byte[]> handleInternal(
            StompHeaderAccessor errorHeaderAccessor,
            byte[] errorPayload,
            Throwable cause,
            StompHeaderAccessor clientHeaderAccessor) {
        AccessDeniedException accessDenied = findCause(cause, AccessDeniedException.class);
        if (accessDenied != null) {
            String message = accessDenied.getMessage();
            if (StompSecurityChannelInterceptor.READ_ONLY_DENIED_MESSAGE.equals(message)) {
                errorHeaderAccessor.setMessage(StompSecurityChannelInterceptor.READ_ONLY_DENIED_MESSAGE);
                errorHeaderAccessor.setNativeHeader("x-error-code", "READ_ONLY");
            } else {
                String safeMsg = (message == null || message.isBlank()) ? "STOMP access denied" : message;
                errorHeaderAccessor.setMessage(safeMsg);
                errorHeaderAccessor.setNativeHeader("x-error-code", "FORBIDDEN");
            }
            return super.handleInternal(errorHeaderAccessor, new byte[0], cause, clientHeaderAccessor);
        }

        IllegalArgumentException illegalArg = findCause(cause, IllegalArgumentException.class);
        if (illegalArg != null && illegalArg.getMessage() != null && !illegalArg.getMessage().isBlank()) {
            errorHeaderAccessor.setMessage(illegalArg.getMessage());
            errorHeaderAccessor.setNativeHeader("x-error-code", "INVALID_REQUEST");
            return super.handleInternal(errorHeaderAccessor, new byte[0], cause, clientHeaderAccessor);
        }

        String headerMsg = errorHeaderAccessor.getMessage();
        if (headerMsg == null || headerMsg.contains("ExecutorSubscribableChannel")) {
            errorHeaderAccessor.setMessage("STOMP message rejected");
        }
        errorHeaderAccessor.setNativeHeader("x-error-code", "STOMP_ERROR");
        return super.handleInternal(errorHeaderAccessor, new byte[0], cause, clientHeaderAccessor);
    }

    private static <T extends Throwable> T findCause(Throwable root, Class<T> targetType) {
        Set<Throwable> visited = new HashSet<>();
        Throwable current = root;
        while (current != null && visited.add(current) && visited.size() <= 16) {
            if (targetType.isInstance(current)) {
                return targetType.cast(current);
            }
            current = current.getCause();
        }
        return null;
    }
}

