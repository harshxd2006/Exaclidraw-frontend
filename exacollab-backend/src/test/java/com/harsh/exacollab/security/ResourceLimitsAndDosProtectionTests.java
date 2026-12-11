package com.harsh.exacollab.security;

import com.harsh.exacollab.controller.CollaborationController;
import com.harsh.exacollab.dto.DrawingDeltaMessage;
import com.harsh.exacollab.dto.DrawingRequest;
import com.harsh.exacollab.entity.Drawing;
import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.entity.RoomRole;
import com.harsh.exacollab.entity.RoomState;
import com.harsh.exacollab.exception.PayloadTooLargeException;
import com.harsh.exacollab.exception.RateLimitExceededException;
import com.harsh.exacollab.repository.DrawingRepository;
import com.harsh.exacollab.repository.RoomRepository;
import com.harsh.exacollab.repository.RoomStateRepository;
import com.harsh.exacollab.service.DrawingService;
import com.harsh.exacollab.service.RateLimitService;
import com.harsh.exacollab.service.RoomAuthorizationService;
import com.harsh.exacollab.service.RoomLockService;
import com.harsh.exacollab.service.RoomPresenceService;
import com.harsh.exacollab.service.RoomStateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ResourceLimitsAndDosProtectionTests {

    private DrawingRepository drawingRepository;
    private RoomRepository roomRepository;
    private RoomStateRepository roomStateRepository;
    private RoomLockService roomLockService;

    private final String roomId = "room-dos-test";
    private final String sessionId = "sess-dos-1";

    @BeforeEach
    void setUp() {
        drawingRepository = mock(DrawingRepository.class);
        roomRepository = mock(RoomRepository.class);
        roomStateRepository = mock(RoomStateRepository.class);
        roomLockService = new RoomLockService(mock(SimpMessagingTemplate.class));
        when(roomRepository.existsById(roomId)).thenReturn(true);
    }

    @Test
    void drawingServiceRejectsOversizedSceneDataExcessElementsAndInvalidElements() {
        DrawingService drawingService = new DrawingService(drawingRepository, 2048, 3);
        UUID ownerId = UUID.randomUUID();
        when(drawingRepository.save(any(Drawing.class))).thenAnswer(inv -> inv.getArgument(0));

        // 1. Legitimate small drawing succeeds.
        DrawingRequest validReq = new DrawingRequest();
        validReq.setTitle("Valid Diagram");
        validReq.setSceneData(Map.of("elements", List.of(validRect("el-ok-1"))));
        Drawing saved = drawingService.saveDrawing(validReq, ownerId);
        assertEquals("Valid Diagram", saved.getTitle());

        // 2. Excess elements rejected with PayloadTooLargeException (HTTP 413).
        DrawingRequest tooManyEls = new DrawingRequest();
        tooManyEls.setTitle("Too Many");
        tooManyEls.setSceneData(Map.of("elements", List.of(
                validRect("e1"), validRect("e2"), validRect("e3"), validRect("e4")
        )));
        assertThrows(PayloadTooLargeException.class, () -> drawingService.saveDrawing(tooManyEls, ownerId));

        // 3. Oversized sceneData rejected with PayloadTooLargeException (HTTP 413).
        Map<String, Object> hugeTextEl = validText("huge-text", "x".repeat(3000));
        DrawingRequest oversizedScene = new DrawingRequest();
        oversizedScene.setTitle("Huge Scene");
        oversizedScene.setSceneData(Map.of("elements", List.of(hugeTextEl)));
        assertThrows(PayloadTooLargeException.class, () -> drawingService.saveDrawing(oversizedScene, ownerId));

        // 4. Malicious/invalid element rejected with IllegalArgumentException.
        Map<String, Object> badEl = validRect("bad-el");
        badEl.put("width", "10\" onload=\"alert(1)");
        DrawingRequest badReq = new DrawingRequest();
        badReq.setTitle("Bad Element");
        badReq.setSceneData(Map.of("elements", List.of(badEl)));
        assertThrows(IllegalArgumentException.class, () -> drawingService.saveDrawing(badReq, ownerId));
    }

    @Test
    void tombstoneCleanupBoundsGrowthPreventsStaleResurrectionAndAllowsAuthorizedRecovery() {
        int maxTombstones = 4;
        RoomStateService service = new RoomStateService(
                roomStateRepository, roomRepository, roomLockService,
                1000, maxTombstones, 100L, 1000L
        );

        RoomState state = emptyState();
        when(roomStateRepository.findByRoomIdForUpdate(roomId)).thenReturn(Optional.of(state));
        when(roomStateRepository.save(any(RoomState.class))).thenAnswer(inv -> inv.getArgument(0));

        // Create and delete 8 elements -> exceeds maxTombstones = 4 and triggers compaction.
        for (int i = 1; i <= 8; i++) {
            String id = "el-tomb-" + i;
            DrawingDeltaMessage create = new DrawingDeltaMessage();
            create.setUpsertedElements(List.of(validRect(id)));
            service.mergeRoomDelta(roomId, sessionId, "alice", create);

            assertTrue(roomLockService.tryAcquireLock(roomId, id, sessionId, "alice", "c1"));
            DrawingDeltaMessage del = new DrawingDeltaMessage();
            del.setDeletedElementVersions(Map.of(id, 2L + i)); // varying deletion versions 3..10
            service.mergeRoomDelta(roomId, sessionId, "alice", del);
            roomLockService.releaseLock(roomId, id, sessionId);
        }

        // Map size never exceeds maxTombstones; newest tombstones & compaction floor are preserved.
        assertTrue(state.getDeletedElementVersions().size() <= maxTombstones);
        assertTrue(state.getElements().isEmpty());
        assertTrue(state.getDeletedElementVersions().getOrDefault(RoomStateService.TOMBSTONE_FLOOR_KEY, 0L) >= 7L);
        assertFalse(state.getDeletedElementVersions().containsKey("el-tomb-1"));

        // Stale version=1 update for compacted element "el-tomb-1" cannot resurrect it!
        Map<String, Object> staleV1 = validRect("el-tomb-1");
        DrawingDeltaMessage staleDelta1 = new DrawingDeltaMessage();
        staleDelta1.setUpsertedElements(List.of(staleV1));
        DrawingDeltaMessage staleRes1 = service.mergeRoomDelta(roomId, sessionId, "alice", staleDelta1);
        assertTrue(staleRes1.getUpsertedElements().isEmpty());
        assertTrue(staleRes1.getDeletedElementVersions().containsKey("el-tomb-1"));
        assertTrue(state.getElements().isEmpty());

        // Stale multi-version replay (version=5 <= floorVersion=7) also cannot resurrect it!
        Map<String, Object> staleV5 = validRect("el-tomb-1");
        staleV5.put("version", 5);
        DrawingDeltaMessage staleDelta5 = new DrawingDeltaMessage();
        staleDelta5.setUpsertedElements(List.of(staleV5));
        DrawingDeltaMessage staleRes5 = service.mergeRoomDelta(roomId, sessionId, "alice", staleDelta5);
        assertTrue(staleRes5.getUpsertedElements().isEmpty());
        assertTrue(state.getElements().isEmpty());

        // Legitimate new shape creation (version=1, new ID) still works after cleanup!
        DrawingDeltaMessage brandNew = new DrawingDeltaMessage();
        brandNew.setUpsertedElements(List.of(validRect("el-brand-new")));
        DrawingDeltaMessage newRes = service.mergeRoomDelta(roomId, sessionId, "alice", brandNew);
        assertEquals(1, newRes.getUpsertedElements().size());

        // Authorized recovery of compacted "el-tomb-1" WITH lock and version > floorVersion succeeds!
        long floor = state.getDeletedElementVersions().get(RoomStateService.TOMBSTONE_FLOOR_KEY);
        assertTrue(roomLockService.tryAcquireLock(roomId, "el-tomb-1", sessionId, "alice", "c1"));
        Map<String, Object> recovered = validRect("el-tomb-1");
        recovered.put("version", floor + 1);
        DrawingDeltaMessage recoverDelta = new DrawingDeltaMessage();
        recoverDelta.setUpsertedElements(List.of(recovered));
        DrawingDeltaMessage recoverRes = service.mergeRoomDelta(roomId, sessionId, "alice", recoverDelta);
        assertEquals(1, recoverRes.getUpsertedElements().size());
        assertEquals("el-tomb-1", recoverRes.getUpsertedElements().get(0).get("id"));
    }

    @Test
    void persistedTombstoneProtectionSurvivesCacheCleanupAndBackendRestart() {
        int maxTombstones = 4;
        RoomStateService service = new RoomStateService(
                roomStateRepository, roomRepository, roomLockService,
                1000, maxTombstones, 100L, 1000L
        );

        RoomState state = emptyState();
        when(roomStateRepository.findByRoomIdForUpdate(roomId)).thenReturn(Optional.of(state));
        when(roomStateRepository.save(any(RoomState.class))).thenAnswer(inv -> inv.getArgument(0));

        // 1. Delete elements and compact tombstones (including target "el-persist-1" deleted at v=2).
        for (int i = 1; i <= 7; i++) {
            String id = "el-persist-" + i;
            DrawingDeltaMessage create = new DrawingDeltaMessage();
            create.setUpsertedElements(List.of(validRect(id)));
            service.mergeRoomDelta(roomId, sessionId, "alice", create);

            assertTrue(roomLockService.tryAcquireLock(roomId, id, sessionId, "alice", "c1"));
            DrawingDeltaMessage del = new DrawingDeltaMessage();
            del.setDeletedElementVersions(Map.of(id, 1L + i)); // el-persist-1 -> v=2
            service.mergeRoomDelta(roomId, sessionId, "alice", del);
            roomLockService.releaseLock(roomId, id, sessionId);
        }

        assertFalse(state.getDeletedElementVersions().containsKey("el-persist-1"));
        assertNotNull(state.getEvictedTombstoneBloom());
        assertTrue(state.getEvictedTombstoneBloom().length() <= 10_924);
        assertTrue(state.getElements().isEmpty());

        // 2. Stale version=1 and version=2 recreation fail before restart.
        for (int staleVer : new int[]{1, 2}) {
            Map<String, Object> stale = validRect("el-persist-1");
            stale.put("version", staleVer);
            DrawingDeltaMessage staleMsg = new DrawingDeltaMessage();
            staleMsg.setUpsertedElements(List.of(stale));
            DrawingDeltaMessage res = service.mergeRoomDelta(roomId, sessionId, "alice", staleMsg);
            assertTrue(res.getUpsertedElements().isEmpty());
            assertTrue(res.getDeletedElementVersions().containsKey("el-persist-1"));
            assertTrue(state.getElements().isEmpty());
        }

        // 3. Clear in-memory Bloom cache AND reconstruct fresh RoomStateService + RoomLockService (simulating backend restart).
        service.clearInMemoryBloomCache();
        RoomLockService restartedLockService = new RoomLockService(mock(SimpMessagingTemplate.class));
        RoomStateService restartedService = new RoomStateService(
                roomStateRepository, roomRepository, restartedLockService,
                1000, maxTombstones, 100L, 1000L
        );
        String newSessionId = "sess-restarted-1";

        // 4. Repeat stale version=1 and version=2 recreation attempts after cache cleanup and restart -> STILL blocked!
        for (int staleVer : new int[]{1, 2}) {
            Map<String, Object> stale = validRect("el-persist-1");
            stale.put("version", staleVer);
            DrawingDeltaMessage staleMsg = new DrawingDeltaMessage();
            staleMsg.setUpsertedElements(List.of(stale));
            DrawingDeltaMessage res = restartedService.mergeRoomDelta(roomId, newSessionId, "alice", staleMsg);
            assertTrue(res.getUpsertedElements().isEmpty());
            assertTrue(res.getDeletedElementVersions().containsKey("el-persist-1"));
            assertTrue(state.getElements().isEmpty());
        }

        // 5. Legitimate new element creation (version=1, brand-new ID) works after restart.
        DrawingDeltaMessage brandNew = new DrawingDeltaMessage();
        brandNew.setUpsertedElements(List.of(validRect("el-new-after-restart")));
        DrawingDeltaMessage brandNewRes = restartedService.mergeRoomDelta(roomId, newSessionId, "alice", brandNew);
        assertEquals(1, brandNewRes.getUpsertedElements().size());
        assertEquals("el-new-after-restart", brandNewRes.getUpsertedElements().get(0).get("id"));

        // 6. Authorized Undo (lock + version > floor) and Redo (subsequent lock-protected deletion) work after restart.
        long floor = state.getDeletedElementVersions().get(RoomStateService.TOMBSTONE_FLOOR_KEY);
        assertTrue(restartedLockService.tryAcquireLock(roomId, "el-persist-1", newSessionId, "alice", "c1"));

        Map<String, Object> undoRestore = validRect("el-persist-1");
        undoRestore.put("version", floor + 1);
        DrawingDeltaMessage undoMsg = new DrawingDeltaMessage();
        undoMsg.setUpsertedElements(List.of(undoRestore));
        DrawingDeltaMessage undoRes = restartedService.mergeRoomDelta(roomId, newSessionId, "alice", undoMsg);
        assertEquals(1, undoRes.getUpsertedElements().size());
        assertEquals("el-persist-1", undoRes.getUpsertedElements().get(0).get("id"));

        DrawingDeltaMessage redoDelete = new DrawingDeltaMessage();
        redoDelete.setDeletedElementVersions(Map.of("el-persist-1", floor + 2));
        DrawingDeltaMessage redoRes = restartedService.mergeRoomDelta(roomId, newSessionId, "alice", redoDelete);
        assertTrue(redoRes.getDeletedElementVersions().containsKey("el-persist-1"));
        assertFalse(state.getElements().stream().anyMatch(e -> "el-persist-1".equals(e.get("id"))));
        restartedLockService.releaseLock(roomId, "el-persist-1", newSessionId);
    }

    @Test
    void rejectsExtremeVersionJumpsWhileAllowingLegitimateMovementEdits() {
        RoomStateService service = new RoomStateService(
                roomStateRepository, roomRepository, roomLockService,
                1000, 5000, 50L, 100L
        );
        RoomState state = emptyState();
        when(roomStateRepository.findByRoomIdForUpdate(roomId)).thenReturn(Optional.of(state));
        when(roomStateRepository.save(any(RoomState.class))).thenAnswer(inv -> inv.getArgument(0));

        // 1. Initial version > maxInitialVersion rejected.
        Map<String, Object> hugeInit = validRect("el-init-jump");
        hugeInit.put("version", Long.MAX_VALUE - 10_000L);
        DrawingDeltaMessage initMsg = new DrawingDeltaMessage();
        initMsg.setUpsertedElements(List.of(hugeInit));
        assertTrue(service.mergeRoomDelta(roomId, sessionId, "alice", initMsg).getUpsertedElements().isEmpty());

        // 2. Normal creation succeeds.
        DrawingDeltaMessage okInit = new DrawingDeltaMessage();
        okInit.setUpsertedElements(List.of(validRect("el-move-1")));
        assertEquals(1, service.mergeRoomDelta(roomId, sessionId, "alice", okInit).getUpsertedElements().size());

        // 3. Legitimate movement update (v=1 -> v=6) succeeds.
        assertTrue(roomLockService.tryAcquireLock(roomId, "el-move-1", sessionId, "alice", "c1"));
        Map<String, Object> normalMove = validRect("el-move-1");
        normalMove.put("x", 240);
        normalMove.put("version", 6);
        DrawingDeltaMessage moveMsg = new DrawingDeltaMessage();
        moveMsg.setUpsertedElements(List.of(normalMove));
        DrawingDeltaMessage moved = service.mergeRoomDelta(roomId, sessionId, "alice", moveMsg);
        assertEquals(1, moved.getUpsertedElements().size());
        assertEquals(240, moved.getUpsertedElements().get(0).get("x"));

        // 4. Extreme version jump (v=6 -> Long.MAX_VALUE - 10_000) rejected & restores v=6.
        Map<String, Object> pinned = validRect("el-move-1");
        pinned.put("x", 999);
        pinned.put("version", Long.MAX_VALUE - 10_000L);
        DrawingDeltaMessage pinMsg = new DrawingDeltaMessage();
        pinMsg.setUpsertedElements(List.of(pinned));
        DrawingDeltaMessage pinRes = service.mergeRoomDelta(roomId, sessionId, "alice", pinMsg);
        assertEquals(1, pinRes.getUpsertedElements().size());
        assertEquals(240, pinRes.getUpsertedElements().get(0).get("x"));
        assertEquals(6L, ((Number) pinRes.getUpsertedElements().get(0).get("version")).longValue());

        // 5. Extreme deletion version jump rejected & preserves existing shape.
        DrawingDeltaMessage extremeDel = new DrawingDeltaMessage();
        extremeDel.setDeletedElementVersions(Map.of("el-move-1", Long.MAX_VALUE - 10_000L));
        DrawingDeltaMessage delRes = service.mergeRoomDelta(roomId, sessionId, "alice", extremeDel);
        assertTrue(delRes.getDeletedElementVersions().isEmpty());
        assertEquals(1, state.getElements().size());

        // 6. Future legitimate edit (v=6 -> v=7) is NOT blocked by the rejected pinning attempt!
        Map<String, Object> nextMove = validRect("el-move-1");
        nextMove.put("x", 300);
        nextMove.put("version", 7);
        DrawingDeltaMessage nextMsg = new DrawingDeltaMessage();
        nextMsg.setUpsertedElements(List.of(nextMove));
        DrawingDeltaMessage nextRes = service.mergeRoomDelta(roomId, sessionId, "alice", nextMsg);
        assertEquals(300, nextRes.getUpsertedElements().get(0).get("x"));
    }

    @Test
    void wsTicketServiceEnforcesMaxPendingPurgesExpiredAndRemainsSingleUseUnderConcurrency() throws Exception {
        // Max 5 pending tickets, 1s TTL for expiration test.
        WsTicketService limitedService = new WsTicketService(1, 5);
        UUID userId = UUID.randomUUID();
        List<WsTicketService.WsTicket> issued = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            issued.add(limitedService.issueTicket(userId, "alice"));
        }
        assertEquals(5, limitedService.getPendingTicketCount());

        // 6th ticket rejected while 5 active.
        assertThrows(RateLimitExceededException.class, () -> limitedService.issueTicket(userId, "alice"));
        assertEquals(5, limitedService.getPendingTicketCount());

        // Wait for TTL expiry -> expired tickets purged cleanly and new issue succeeds!
        Thread.sleep(1150);
        WsTicketService.WsTicket afterExpiry = limitedService.issueTicket(userId, "alice");
        assertNotNull(afterExpiry);
        assertEquals(1, limitedService.getPendingTicketCount());

        // Concurrent single-use consumption race on a fresh 30s ticket.
        WsTicketService concurrentService = new WsTicketService(30, 50);
        String token = concurrentService.issueTicket(userId, "alice").ticket();

        int threads = 24;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await(5, TimeUnit.SECONDS);
                    if (concurrentService.consumeTicket(token).isPresent()) {
                        successCount.incrementAndGet();
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));

        assertEquals(1, successCount.get(), "Exactly one concurrent consumer may redeem a single-use WS ticket");
        assertEquals(0, concurrentService.getPendingTicketCount());
    }

    @Test
    void stompDrawingDeltaRateLimitStopsFloodingWithoutBlockingNormalCollaboration() {
        UUID aliceId = UUID.randomUUID();
        AuthenticatedUserPrincipal principal = new AuthenticatedUserPrincipal(aliceId, "alice");

        WsSessionRegistry sessionRegistry = new WsSessionRegistry();
        sessionRegistry.registerSession(sessionId, aliceId, "alice", "client-1");
        sessionRegistry.authorizeRoom(sessionId, roomId);

        RoomAuthorizationService authService = mock(RoomAuthorizationService.class);
        RoomMember member = new RoomMember();
        member.setRoomId(roomId);
        member.setUserId(aliceId);
        member.setRole(RoomRole.EDITOR);
        when(authService.requireMembership(roomId, aliceId)).thenReturn(member);

        RateLimitService tightWsLimiter = new RateLimitService(
                true, false,
                10, 15, 60,
                10, 300,
                20, 60,
                20, 60,
                15, 60,
                30, 60,
                3, 60 // max 3 STOMP drawing-deltas per 60s
        );

        RoomStateService mockRoomStateService = mock(RoomStateService.class);
        DrawingDeltaMessage accepted = new DrawingDeltaMessage();
        accepted.setUpsertedElements(List.of());
        accepted.setDeletedElementVersions(Map.of());
        when(mockRoomStateService.mergeRoomDelta(any(), any(), any(), any())).thenReturn(accepted);

        CollaborationController controller = new CollaborationController(
                mock(SimpMessagingTemplate.class),
                mockRoomStateService,
                mock(RoomPresenceService.class),
                roomLockService,
                authService,
                sessionRegistry,
                tightWsLimiter
        );

        DrawingDeltaMessage delta = new DrawingDeltaMessage();
        for (int i = 0; i < 3; i++) {
            controller.syncDrawingDelta(roomId, sessionId, principal, delta);
        }

        // 4th rapid update throws IllegalArgumentException (dropped safely by @MessageExceptionHandler).
        assertThrows(IllegalArgumentException.class,
                () -> controller.syncDrawingDelta(roomId, sessionId, principal, delta));
        verify(mockRoomStateService, org.mockito.Mockito.times(3)).mergeRoomDelta(any(), any(), any(), any());
    }

    private RoomState emptyState() {
        RoomState state = new RoomState();
        state.setRoomId(roomId);
        state.setSender("alice");
        state.setElements(new ArrayList<>());
        state.setDeletedElementVersions(new HashMap<>());
        return state;
    }

    private static Map<String, Object> validRect(String id) {
        Map<String, Object> rect = new HashMap<>();
        rect.put("id", id);
        rect.put("type", "rectangle");
        rect.put("x", 10);
        rect.put("y", 20);
        rect.put("width", 100);
        rect.put("height", 80);
        rect.put("strokeColor", "#1e1e24");
        rect.put("backgroundColor", "transparent");
        rect.put("opacity", 100);
        rect.put("version", 1);
        return rect;
    }

    private static Map<String, Object> validText(String id, String text) {
        Map<String, Object> el = new HashMap<>();
        el.put("id", id);
        el.put("type", "text");
        el.put("x", 10);
        el.put("y", 20);
        el.put("width", 100);
        el.put("height", 30);
        el.put("text", text);
        el.put("fontSize", 20);
        el.put("fontFamily", "Caveat");
        el.put("version", 1);
        return el;
    }
}

