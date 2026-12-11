package com.harsh.exacollab.listener;

import com.harsh.exacollab.security.WsSessionRegistry;
import com.harsh.exacollab.security.WsTransportSessionTracker;
import com.harsh.exacollab.service.RoomLockService;
import com.harsh.exacollab.service.RoomMemberEvictedEvent;
import com.harsh.exacollab.service.RoomMemberRoleDowngradedEvent;
import com.harsh.exacollab.service.RoomPresenceService;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

@Component
public class WebSocketEventListener {

    public static final CloseStatus EVICTED_CLOSE_STATUS = new CloseStatus(4003, "Removed from room");

    private final RoomPresenceService roomPresenceService;
    private final RoomLockService roomLockService;
    private final WsSessionRegistry wsSessionRegistry;
    private final WsTransportSessionTracker wsTransportSessionTracker;

    public WebSocketEventListener(
            RoomPresenceService roomPresenceService,
            RoomLockService roomLockService,
            WsSessionRegistry wsSessionRegistry,
            WsTransportSessionTracker wsTransportSessionTracker) {
        this.roomPresenceService = roomPresenceService;
        this.roomLockService = roomLockService;
        this.wsSessionRegistry = wsSessionRegistry;
        this.wsTransportSessionTracker = wsTransportSessionTracker;
    }

    @EventListener
    public void handleDisconnect(SessionDisconnectEvent event) {
        String sessionId = event.getSessionId();
        roomLockService.releaseLocksForSession(sessionId);
        roomPresenceService.removeUser(sessionId);
        wsSessionRegistry.removeSession(sessionId);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handleMemberEvicted(RoomMemberEvictedEvent event) {
        if (event == null || event.sessionIds() == null) {
            return;
        }
        for (String sessionId : event.sessionIds()) {
            roomLockService.releaseLocksForSession(sessionId);
            roomPresenceService.removeUser(sessionId);
            wsSessionRegistry.removeSession(sessionId);
            wsTransportSessionTracker.closeSession(sessionId, EVICTED_CLOSE_STATUS);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handleMemberRoleDowngraded(RoomMemberRoleDowngradedEvent event) {
        if (event == null || event.sessionIds() == null) {
            return;
        }
        for (String sessionId : event.sessionIds()) {
            roomLockService.releaseLocksForSession(sessionId);
        }
    }
}
