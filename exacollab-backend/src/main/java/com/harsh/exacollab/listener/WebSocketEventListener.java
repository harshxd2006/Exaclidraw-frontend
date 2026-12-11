package com.harsh.exacollab.listener;

import com.harsh.exacollab.dto.RoomMembershipMessage;
import com.harsh.exacollab.security.WsSessionRegistry;
import com.harsh.exacollab.security.WsTicketService;
import com.harsh.exacollab.security.WsTransportSessionTracker;
import com.harsh.exacollab.service.RoomLockService;
import com.harsh.exacollab.service.RoomMemberEvictedEvent;
import com.harsh.exacollab.service.RoomMemberRoleDowngradedEvent;
import com.harsh.exacollab.service.RoomMembershipChangedEvent;
import com.harsh.exacollab.service.RoomPresenceService;
import com.harsh.exacollab.service.WebSocketSessionInvalidationEvent;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.List;

@Component
public class WebSocketEventListener {

    public static final CloseStatus EVICTED_CLOSE_STATUS = new CloseStatus(4003, "Removed from room");
    public static final CloseStatus SESSION_REVOKED_CLOSE_STATUS = new CloseStatus(4401, "Session revoked");
    public static final CloseStatus ACCOUNT_DISABLED_CLOSE_STATUS = new CloseStatus(4403, "Account disabled or removed");

    private final RoomPresenceService roomPresenceService;
    private final RoomLockService roomLockService;
    private final WsSessionRegistry wsSessionRegistry;
    private final WsTransportSessionTracker wsTransportSessionTracker;
    private final WsTicketService wsTicketService;
    private final SimpMessagingTemplate messagingTemplate;

    public WebSocketEventListener(
            RoomPresenceService roomPresenceService,
            RoomLockService roomLockService,
            WsSessionRegistry wsSessionRegistry,
            WsTransportSessionTracker wsTransportSessionTracker) {
        this(roomPresenceService, roomLockService, wsSessionRegistry, wsTransportSessionTracker, null, null);
    }

    public WebSocketEventListener(
            RoomPresenceService roomPresenceService,
            RoomLockService roomLockService,
            WsSessionRegistry wsSessionRegistry,
            WsTransportSessionTracker wsTransportSessionTracker,
            WsTicketService wsTicketService) {
        this(roomPresenceService, roomLockService, wsSessionRegistry, wsTransportSessionTracker, wsTicketService, null);
    }

    @Autowired
    public WebSocketEventListener(
            RoomPresenceService roomPresenceService,
            RoomLockService roomLockService,
            WsSessionRegistry wsSessionRegistry,
            WsTransportSessionTracker wsTransportSessionTracker,
            WsTicketService wsTicketService,
            ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider) {
        this.roomPresenceService = roomPresenceService;
        this.roomLockService = roomLockService;
        this.wsSessionRegistry = wsSessionRegistry;
        this.wsTransportSessionTracker = wsTransportSessionTracker;
        this.wsTicketService = wsTicketService;
        this.messagingTemplate = messagingTemplateProvider != null ? messagingTemplateProvider.getIfAvailable() : null;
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
        terminateSessions(event.sessionIds(), EVICTED_CLOSE_STATUS);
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

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handleMembershipChanged(RoomMembershipChangedEvent event) {
        if (event == null || messagingTemplate == null || event.roomId() == null || event.roomId().isBlank()) {
            return;
        }
        messagingTemplate.convertAndSend(
                "/topic/rooms/" + event.roomId() + "/members",
                new RoomMembershipMessage(
                        event.roomId(),
                        event.targetUserId(),
                        event.targetUsername(),
                        event.role(),
                        event.action()
                )
        );
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handleSessionInvalidated(WebSocketSessionInvalidationEvent event) {
        if (event == null || event.scope() == null) {
            return;
        }

        List<String> targetSessions;
        CloseStatus status;

        switch (event.scope()) {
            case TOKEN_JTI -> {
                if (wsTicketService != null) {
                    wsTicketService.revokeTicketsByJti(event.tokenJti());
                }
                targetSessions = wsSessionRegistry.getSessionIdsForTokenJti(event.tokenJti());
                status = SESSION_REVOKED_CLOSE_STATUS;
            }
            case USER_ACCOUNT -> {
                if (wsTicketService != null) {
                    wsTicketService.revokeTicketsForUser(event.userId());
                }
                targetSessions = wsSessionRegistry.getSessionIdsForUser(event.userId());
                status = ACCOUNT_DISABLED_CLOSE_STATUS;
            }
            case USER_TOKEN_VERSION -> {
                if (wsTicketService != null) {
                    wsTicketService.revokeTicketsForUserBeforeVersion(event.userId(), event.minimumTokenVersion());
                }
                targetSessions = wsSessionRegistry.getSessionIdsForUserBeforeVersion(
                        event.userId(),
                        event.minimumTokenVersion()
                );
                status = SESSION_REVOKED_CLOSE_STATUS;
            }
            default -> {
                return;
            }
        }

        terminateSessions(targetSessions, status);
    }

    private void terminateSessions(List<String> sessionIds, CloseStatus status) {
        if (sessionIds == null || sessionIds.isEmpty()) {
            return;
        }
        for (String sessionId : sessionIds) {
            roomLockService.releaseLocksForSession(sessionId);
            roomPresenceService.removeUser(sessionId);
            wsSessionRegistry.removeSession(sessionId);
            wsTransportSessionTracker.closeSession(sessionId, status);
        }
    }
}
