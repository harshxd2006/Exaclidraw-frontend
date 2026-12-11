package com.harsh.exacollab.security;

import com.harsh.exacollab.dto.DrawingDeltaMessage;
import com.harsh.exacollab.entity.RoomState;
import com.harsh.exacollab.repository.RoomRepository;
import com.harsh.exacollab.repository.RoomStateRepository;
import com.harsh.exacollab.service.RoomLockService;
import com.harsh.exacollab.service.RoomStateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RoomStateServiceValidationTests {

    private RoomStateRepository roomStateRepository;
    private RoomRepository roomRepository;
    private RoomLockService roomLockService;
    private RoomStateService roomStateService;

    private final String roomId = "room-validation-test";
    private final String sessionId = "sess-editor-1";

    @BeforeEach
    void setUp() {
        roomStateRepository = mock(RoomStateRepository.class);
        roomRepository = mock(RoomRepository.class);
        roomLockService = new RoomLockService(mock(SimpMessagingTemplate.class));
        roomStateService = new RoomStateService(roomStateRepository, roomRepository, roomLockService);

        when(roomRepository.existsById(roomId)).thenReturn(true);
    }

    private RoomState emptyRoomState() {
        RoomState state = new RoomState();
        state.setRoomId(roomId);
        state.setSender("alice");
        state.setElements(new ArrayList<>());
        state.setDeletedElementVersions(new HashMap<>());
        return state;
    }

    @Test
    void rejectsMaliciousAttributeInjectionAndNonFiniteElementValues() {
        when(roomStateRepository.findByRoomIdForUpdate(roomId)).thenReturn(Optional.of(emptyRoomState()));

        Map<String, Object> injectedWidth = new HashMap<>(validRect("el-bad-width"));
        injectedWidth.put("width", "10\" onload=\"alert(1)");

        Map<String, Object> nanCoords = new HashMap<>(validRect("el-nan"));
        nanCoords.put("x", Double.NaN);

        Map<String, Object> infHeight = new HashMap<>(validRect("el-inf"));
        infHeight.put("height", Double.POSITIVE_INFINITY);

        Map<String, Object> badPoints = new HashMap<>(validRect("el-bad-pts"));
        badPoints.put("type", "freedraw");
        badPoints.put("points", List.of(List.of(0, "10\" onload=\"alert(1)")));

        Map<String, Object> badColor = new HashMap<>(validRect("el-bad-color"));
        badColor.put("strokeColor", "#000\" onload=\"alert(1)");

        Map<String, Object> badType = new HashMap<>(validRect("el-bad-type"));
        badType.put("type", "script");

        Map<String, Object> badEventKey = new HashMap<>(validRect("el-event-key"));
        badEventKey.put("onload", "alert(1)");

        DrawingDeltaMessage delta = new DrawingDeltaMessage();
        delta.setUpsertedElements(List.of(
                injectedWidth,
                nanCoords,
                infHeight,
                badPoints,
                badColor,
                badType,
                badEventKey
        ));

        DrawingDeltaMessage accepted = roomStateService.mergeRoomDelta(roomId, sessionId, "alice", delta);

        assertTrue(accepted.getUpsertedElements().isEmpty());
        verify(roomStateRepository, never()).save(any());
    }

    @Test
    void maliciousUpdateRestoresAuthoritativeElementInsteadOfPersisting() {
        Map<String, Object> existingRect = validRect("el-existing-1");
        RoomState state = emptyRoomState();
        state.setElements(new ArrayList<>(List.of(existingRect)));
        when(roomStateRepository.findByRoomIdForUpdate(roomId)).thenReturn(Optional.of(state));
        assertTrue(roomLockService.tryAcquireLock(roomId, "el-existing-1", sessionId, "alice", "client-1"));

        Map<String, Object> maliciousUpdate = new HashMap<>(existingRect);
        maliciousUpdate.put("version", 2);
        maliciousUpdate.put("opacity", "100\" onload=\"alert(1)");

        DrawingDeltaMessage delta = new DrawingDeltaMessage();
        delta.setUpsertedElements(List.of(maliciousUpdate));

        DrawingDeltaMessage accepted = roomStateService.mergeRoomDelta(roomId, sessionId, "alice", delta);

        verify(roomStateRepository, never()).save(any());
        assertEquals(1, accepted.getUpsertedElements().size());
        assertEquals(100, accepted.getUpsertedElements().get(0).get("opacity"));
    }

    @Test
    void acceptsLegitimateShapesLinesArrowsFreehandAndText() {
        when(roomStateRepository.findByRoomIdForUpdate(roomId)).thenReturn(Optional.of(emptyRoomState()));

        Map<String, Object> rect = validRect("rect-1");

        Map<String, Object> arrow = new HashMap<>();
        arrow.put("id", "arrow-1");
        arrow.put("type", "arrow");
        arrow.put("x", 100);
        arrow.put("y", 200);
        arrow.put("width", -80);
        arrow.put("height", 60);
        arrow.put("points", List.of(List.of(0, 0), List.of(-80, 60)));
        arrow.put("label", "flow -> next");
        arrow.put("labelColor", "");
        arrow.put("endArrowhead", "arrow");
        arrow.put("version", 1);

        Map<String, Object> freedraw = new HashMap<>();
        freedraw.put("id", "free-1");
        freedraw.put("type", "freedraw");
        freedraw.put("x", 10);
        freedraw.put("y", 15);
        freedraw.put("width", 0);
        freedraw.put("height", 0);
        freedraw.put("points", List.of(List.of(0, 0), List.of(5.5, 8.25)));
        freedraw.put("version", 1);

        Map<String, Object> text = new HashMap<>();
        text.put("id", "text-1");
        text.put("type", "text");
        text.put("x", 50);
        text.put("y", 60);
        text.put("width", 120);
        text.put("height", 28);
        text.put("text", "Hello <Collab> & World");
        text.put("fontSize", 20);
        text.put("fontFamily", 1);
        text.put("lineHeight", 1.25);
        text.put("textAlign", "left");
        text.put("version", 1);

        DrawingDeltaMessage delta = new DrawingDeltaMessage();
        delta.setUpsertedElements(List.of(rect, arrow, freedraw, text));

        DrawingDeltaMessage accepted = roomStateService.mergeRoomDelta(roomId, sessionId, "alice", delta);

        assertEquals(4, accepted.getUpsertedElements().size());
        verify(roomStateRepository).save(any(RoomState.class));
    }

    @Test
    void validatesFontFamilyAllowlistAndRejectsMaliciousOrInvalidFontValues() {
        when(roomStateRepository.findByRoomIdForUpdate(roomId)).thenReturn(Optional.of(emptyRoomState()));

        List<Object> maliciousFonts = List.of(
                "Caveat\" onload=\"alert(1)",
                "<svg onload=alert(1)>",
                "Inter; expression(alert(1))",
                "a".repeat(80),
                "UnlistedFont",
                99,
                1.5,
                Double.NaN,
                true,
                Map.of("name", "Inter")
        );

        List<Map<String, Object>> badElements = new ArrayList<>();
        int idx = 0;
        for (Object font : maliciousFonts) {
            Map<String, Object> el = validText("bad-ff-" + (idx++));
            el.put("fontFamily", font);
            badElements.add(el);
        }

        DrawingDeltaMessage badDelta = new DrawingDeltaMessage();
        badDelta.setUpsertedElements(badElements);
        DrawingDeltaMessage badAccepted = roomStateService.mergeRoomDelta(roomId, sessionId, "alice", badDelta);
        assertTrue(badAccepted.getUpsertedElements().isEmpty());
        verify(roomStateRepository, never()).save(any());

        Map<String, Object> stringInter = validText("ok-ff-inter");
        stringInter.put("fontFamily", "Inter");

        Map<String, Object> stringCourier = validText("ok-ff-courier");
        stringCourier.put("fontFamily", "Courier New");

        Map<String, Object> legacyPreset = validText("ok-ff-preset");
        legacyPreset.put("fontFamily", 2);

        DrawingDeltaMessage goodDelta = new DrawingDeltaMessage();
        goodDelta.setUpsertedElements(List.of(stringInter, stringCourier, legacyPreset));
        DrawingDeltaMessage goodAccepted = roomStateService.mergeRoomDelta(roomId, sessionId, "alice", goodDelta);

        assertEquals(3, goodAccepted.getUpsertedElements().size());
        verify(roomStateRepository).save(any(RoomState.class));
    }

    private static Map<String, Object> validText(String id) {
        Map<String, Object> text = new HashMap<>();
        text.put("id", id);
        text.put("type", "text");
        text.put("x", 50);
        text.put("y", 60);
        text.put("width", 120);
        text.put("height", 28);
        text.put("text", "Hello Font");
        text.put("fontSize", 20);
        text.put("fontFamily", "Caveat");
        text.put("lineHeight", 1.25);
        text.put("textAlign", "left");
        text.put("version", 1);
        return text;
    }

    private static Map<String, Object> validRect(String id) {
        Map<String, Object> rect = new HashMap<>();
        rect.put("id", id);
        rect.put("type", "rectangle");
        rect.put("x", 10);
        rect.put("y", 20);
        rect.put("width", 100);
        rect.put("height", 80);
        rect.put("angle", 0);
        rect.put("strokeColor", "#1e1e24");
        rect.put("backgroundColor", "transparent");
        rect.put("fillStyle", "solid");
        rect.put("strokeWidth", 2);
        rect.put("strokeStyle", "solid");
        rect.put("roughness", 1);
        rect.put("opacity", 100);
        rect.put("version", 1);
        rect.put("isDeleted", false);
        rect.put("isLocked", false);
        rect.put("isHidden", false);
        rect.put("groupIds", List.of());
        return rect;
    }
}

