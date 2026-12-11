package com.harsh.exacollab.security;

import com.harsh.exacollab.dto.CollaborationMessage;
import com.harsh.exacollab.dto.CursorMessage;
import com.harsh.exacollab.dto.DrawingDeltaMessage;
import com.harsh.exacollab.dto.ElementLockMessage;
import com.harsh.exacollab.dto.SelectionMessage;
import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.entity.RoomRole;
import com.harsh.exacollab.repository.DrawingRepository;
import com.harsh.exacollab.repository.RevokedTokenRepository;
import com.harsh.exacollab.repository.RoomInviteRepository;
import com.harsh.exacollab.repository.RoomMemberRepository;
import com.harsh.exacollab.repository.RoomRepository;
import com.harsh.exacollab.repository.RoomStateRepository;
import com.harsh.exacollab.repository.UserRepository;
import com.harsh.exacollab.service.RoomLockService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.annotation.support.SimpAnnotationMethodMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.main.allow-circular-references=false",
        "app.jwt.secret=test-jwt-secret-key-at-least-32-bytes-long-1234",
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
                + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
                + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration"
})
class StompDtoValidationSecurityTests {

    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private RevokedTokenRepository revokedTokenRepository;

    @MockitoBean
    private DrawingRepository drawingRepository;

    @MockitoBean
    private RoomRepository roomRepository;

    @MockitoBean
    private RoomMemberRepository roomMemberRepository;

    @MockitoBean
    private RoomInviteRepository roomInviteRepository;

    @MockitoBean
    private RoomStateRepository roomStateRepository;

    @Autowired
    private Validator validator;

    @Autowired
    private SimpAnnotationMethodMessageHandler messageHandler;

    @Autowired
    private StompSecurityChannelInterceptor channelInterceptor;

    @Autowired
    private WsSessionRegistry wsSessionRegistry;

    @Autowired
    private RoomLockService roomLockService;

    private final String roomId = "room-stomp-valid";
    private UUID aliceId;
    private AuthenticatedUserPrincipal alice;

    @BeforeEach
    void setUp() {
        aliceId = UUID.randomUUID();
        alice = new AuthenticatedUserPrincipal(aliceId, "alice");

        wsSessionRegistry.registerSession("sess-stomp-1", aliceId, "alice", "client-alice");
        wsSessionRegistry.authorizeRoom("sess-stomp-1", roomId);

        RoomMember member = new RoomMember();
        member.setRoomId(roomId);
        member.setUserId(aliceId);
        member.setRole(RoomRole.OWNER);

        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, aliceId)).thenReturn(Optional.of(member));
        when(roomMemberRepository.existsByRoomIdAndUserId(roomId, aliceId)).thenReturn(true);
    }

    @Test
    void rejectsMalformedAndOversizedStompDtosViaBeanValidation() {
        // 1. Blank and oversized CollaborationMessage.
        CollaborationMessage blankMsg = new CollaborationMessage();
        blankMsg.setContent("   ");
        assertFalse(validator.validate(blankMsg).isEmpty());

        CollaborationMessage oversizedChat = new CollaborationMessage();
        oversizedChat.setContent("x".repeat(2001));
        assertFalse(validator.validate(oversizedChat).isEmpty());

        // 2. Cursor missing coordinates or out of bounds.
        CursorMessage missingCoords = new CursorMessage();
        assertFalse(validator.validate(missingCoords).isEmpty());

        CursorMessage outOfBoundsCursor = new CursorMessage();
        outOfBoundsCursor.setX(99_999_999.0);
        outOfBoundsCursor.setY(10.0);
        assertFalse(validator.validate(outOfBoundsCursor).isEmpty());

        // 3. Invalid ElementLockMessage elementId.
        ElementLockMessage badLock = new ElementLockMessage();
        badLock.setElementId("bad element/$id");
        assertFalse(validator.validate(badLock).isEmpty());

        // 4. Invalid or oversized SelectionMessage.
        SelectionMessage badSelection = new SelectionMessage();
        badSelection.setSelectedElementIds(List.of("valid-id", "../evil"));
        assertFalse(validator.validate(badSelection).isEmpty());

        List<String> tooManyIds = new ArrayList<>();
        for (int i = 0; i < 501; i++) {
            tooManyIds.add("el-" + i);
        }
        SelectionMessage hugeSelection = new SelectionMessage();
        hugeSelection.setSelectedElementIds(tooManyIds);
        assertFalse(validator.validate(hugeSelection).isEmpty());

        // 5. Oversized DrawingDeltaMessage (> 500 elements or invalid deleted key).
        List<Map<String, Object>> tooManyUpserts = new ArrayList<>();
        for (int i = 0; i < 501; i++) {
            tooManyUpserts.add(Map.of("id", "el-" + i, "type", "rectangle"));
        }
        DrawingDeltaMessage hugeDelta = new DrawingDeltaMessage();
        hugeDelta.setUpsertedElements(tooManyUpserts);
        assertFalse(validator.validate(hugeDelta).isEmpty());

        DrawingDeltaMessage badDeleteKeyDelta = new DrawingDeltaMessage();
        badDeleteKeyDelta.setDeletedElementVersions(Map.of("invalid id!", 1L));
        assertFalse(validator.validate(badDeleteKeyDelta).isEmpty());

        // 6. Valid DTOs pass validation cleanly.
        CursorMessage validCursor = new CursorMessage();
        validCursor.setX(120.5);
        validCursor.setY(240.0);
        assertTrue(validator.validate(validCursor).isEmpty());
    }

    @Test
    void invalidRoomIdAndMalformedStompFramesAreRejectedSafelyAtDispatch() {
        // Invalid room ID blocked by STOMP channel interceptor.
        StompHeaderAccessor badRoomAccessor = StompHeaderAccessor.create(StompCommand.SEND);
        badRoomAccessor.setSessionId("sess-stomp-1");
        badRoomAccessor.setUser(alice);
        badRoomAccessor.setDestination("/app/rooms/../bad/cursor");
        Message<byte[]> badRoomMsg = MessageBuilder.createMessage("{}".getBytes(StandardCharsets.UTF_8),
                badRoomAccessor.getMessageHeaders());
        assertThrows(AccessDeniedException.class, () -> channelInterceptor.preSend(badRoomMsg, (m, t) -> true));

        // Direct dispatch of malformed JSON & out-of-bounds cursor handled safely without side effects.
        Message<byte[]> malformedJsonMsg = createAppSendMessage(
                "/app/rooms/" + roomId + "/cursor",
                "sess-stomp-1",
                alice,
                "{not-valid-json"
        );
        messageHandler.handleMessage(malformedJsonMsg);

        Message<byte[]> invalidLockMsg = createAppSendMessage(
                "/app/rooms/" + roomId + "/lock",
                "sess-stomp-1",
                alice,
                "{\"elementId\":\"bad id!\",\"username\":\"spoofed\"}"
        );
        messageHandler.handleMessage(invalidLockMsg);
        assertFalse(roomLockService.ownsLock(roomId, "bad id!", "sess-stomp-1"));

        // Valid lock message dispatched through handler acquires lock for verified session.
        Message<byte[]> validLockMsg = createAppSendMessage(
                "/app/rooms/" + roomId + "/lock",
                "sess-stomp-1",
                alice,
                "{\"elementId\":\"rect-valid-1\",\"username\":\"spoofed\"}"
        );
        messageHandler.handleMessage(validLockMsg);
        assertTrue(roomLockService.ownsLock(roomId, "rect-valid-1", "sess-stomp-1"));

        // Valid cursor and selection payloads also dispatch cleanly without exceptions.
        Message<byte[]> validCursorMsg = createAppSendMessage(
                "/app/rooms/" + roomId + "/cursor",
                "sess-stomp-1",
                alice,
                "{\"x\":150.0,\"y\":320.0,\"sender\":\"spoofed\"}"
        );
        messageHandler.handleMessage(validCursorMsg);

        Message<byte[]> validSelectionMsg = createAppSendMessage(
                "/app/rooms/" + roomId + "/selection",
                "sess-stomp-1",
                alice,
                "{\"selectedElementIds\":[\"rect-valid-1\"],\"editingElementIds\":[]}"
        );
        messageHandler.handleMessage(validSelectionMsg);
    }

    private static Message<byte[]> createAppSendMessage(
            String destination,
            String sessionId,
            AuthenticatedUserPrincipal user,
            String jsonBody) {
        SimpMessageHeaderAccessor accessor = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        accessor.setDestination(destination);
        accessor.setSessionId(sessionId);
        accessor.setUser(user);
        accessor.setContentType(org.springframework.util.MimeTypeUtils.APPLICATION_JSON);
        accessor.setSessionAttributes(new HashMap<>());
        return MessageBuilder.createMessage(jsonBody.getBytes(StandardCharsets.UTF_8), accessor.getMessageHeaders());
    }
}

