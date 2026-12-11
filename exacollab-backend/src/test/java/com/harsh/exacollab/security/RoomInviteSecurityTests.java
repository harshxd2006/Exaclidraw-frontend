package com.harsh.exacollab.security;

import com.harsh.exacollab.entity.Room;
import com.harsh.exacollab.entity.RoomInvite;
import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.entity.RoomRole;
import com.harsh.exacollab.repository.RoomInviteRepository;
import com.harsh.exacollab.repository.RoomMemberRepository;
import com.harsh.exacollab.repository.RoomRepository;
import com.harsh.exacollab.repository.RoomStateRepository;
import com.harsh.exacollab.repository.UserRepository;
import com.harsh.exacollab.service.RoomAuthorizationService;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.security.access.AccessDeniedException;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RoomInviteSecurityTests {

    private RoomRepository roomRepository;
    private RoomMemberRepository roomMemberRepository;
    private RoomInviteRepository roomInviteRepository;
    private UserRepository userRepository;
    private RoomStateRepository roomStateRepository;
    private WsSessionRegistry wsSessionRegistry;
    private ApplicationEventPublisher eventPublisher;
    private RoomAuthorizationService service;

    private UUID ownerId;
    private UUID editorId;
    private final String roomId = "room-invite-test";
    private Room room;

    @BeforeEach
    void setUp() {
        roomRepository = mock(RoomRepository.class);
        roomMemberRepository = mock(RoomMemberRepository.class);
        roomInviteRepository = mock(RoomInviteRepository.class);
        userRepository = mock(UserRepository.class);
        roomStateRepository = mock(RoomStateRepository.class);
        wsSessionRegistry = new WsSessionRegistry();
        eventPublisher = mock(ApplicationEventPublisher.class);

        service = new RoomAuthorizationService(
                roomRepository,
                roomMemberRepository,
                roomInviteRepository,
                userRepository,
                roomStateRepository,
                wsSessionRegistry,
                eventPublisher
        );

        ownerId = UUID.randomUUID();
        editorId = UUID.randomUUID();

        room = new Room();
        room.setId(roomId);
        room.setName("Private Board");
        room.setOwnerId(ownerId);
        room.setPrivate(true);

        RoomMember ownerMembership = new RoomMember();
        ownerMembership.setRoomId(roomId);
        ownerMembership.setUserId(ownerId);
        ownerMembership.setRole(RoomRole.OWNER);

        RoomMember editorMembership = new RoomMember();
        editorMembership.setRoomId(roomId);
        editorMembership.setUserId(editorId);
        editorMembership.setRole(RoomRole.EDITOR);

        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, ownerId)).thenReturn(Optional.of(ownerMembership));
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, editorId)).thenReturn(Optional.of(editorMembership));
    }

    @Test
    void newInvitationDefaultsToSingleUseAndFirstRedemptionSucceedsWhileSecondFails() {
        Map<String, RoomInvite> invitesByHash = new ConcurrentHashMap<>();
        when(roomInviteRepository.save(any(RoomInvite.class))).thenAnswer(inv -> {
            RoomInvite i = inv.getArgument(0);
            invitesByHash.put(i.getTokenHash(), i);
            return i;
        });
        when(roomInviteRepository.findByTokenHashForUpdate(any())).thenAnswer(inv ->
                Optional.ofNullable(invitesByHash.get(inv.<String>getArgument(0))));

        RoomAuthorizationService.CreatedInvite created = service.createInvite(roomId, ownerId, 24, null);
        assertEquals(1, created.maxUses());

        UUID userB = UUID.randomUUID();
        UUID userC = UUID.randomUUID();
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, userB)).thenReturn(Optional.empty());
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, userC)).thenReturn(Optional.empty());

        RoomAuthorizationService.RoomWithRole joined = service.acceptInvite(roomId, created.token(), userB);
        assertEquals(RoomRole.EDITOR, joined.role());
        assertEquals(1, invitesByHash.values().iterator().next().getUseCount());

        // Second redemption by another user must fail because single-use limit is reached.
        assertThrows(AccessDeniedException.class,
                () -> service.acceptInvite(roomId, created.token(), userC));
    }

    @Test
    void expiredRevokedAndExhaustedInvitationsAreRejected() {
        String expiredRaw = "expired-token";
        RoomInvite expiredInvite = buildInvite(expiredRaw, 1, 0, false, OffsetDateTime.now().minusMinutes(5));
        when(roomInviteRepository.findByTokenHashForUpdate(sha256(expiredRaw)))
                .thenReturn(Optional.of(expiredInvite));

        String revokedRaw = "revoked-token";
        RoomInvite revokedInvite = buildInvite(revokedRaw, 5, 0, true, OffsetDateTime.now().plusHours(12));
        when(roomInviteRepository.findByTokenHashForUpdate(sha256(revokedRaw)))
                .thenReturn(Optional.of(revokedInvite));

        String exhaustedRaw = "exhausted-token";
        RoomInvite exhaustedInvite = buildInvite(exhaustedRaw, 2, 2, false, OffsetDateTime.now().plusHours(12));
        when(roomInviteRepository.findByTokenHashForUpdate(sha256(exhaustedRaw)))
                .thenReturn(Optional.of(exhaustedInvite));

        UUID guestUser = UUID.randomUUID();
        assertThrows(AccessDeniedException.class, () -> service.acceptInvite(roomId, expiredRaw, guestUser));
        assertThrows(AccessDeniedException.class, () -> service.acceptInvite(roomId, revokedRaw, guestUser));
        assertThrows(AccessDeniedException.class, () -> service.acceptInvite(roomId, exhaustedRaw, guestUser));
    }

    @Test
    void legacyUnlimitedInviteWithNullMaxUsesContinuesWorkingUntilExpiredOrRevoked() {
        String legacyRaw = "legacy-unlimited-token";
        RoomInvite legacyInvite = buildInvite(legacyRaw, null, 3, false, OffsetDateTime.now().plusHours(6));
        when(roomInviteRepository.findByTokenHashForUpdate(sha256(legacyRaw)))
                .thenReturn(Optional.of(legacyInvite));
        when(roomInviteRepository.findByRoomIdOrderByCreatedAtDesc(roomId))
                .thenReturn(List.of(legacyInvite));

        UUID userD = UUID.randomUUID();
        when(roomMemberRepository.findByRoomIdAndUserId(roomId, userD)).thenReturn(Optional.empty());

        RoomAuthorizationService.RoomWithRole joined = service.acceptInvite(roomId, legacyRaw, userD);
        assertEquals(RoomRole.EDITOR, joined.role());
        assertEquals(4, legacyInvite.getUseCount());

        List<RoomAuthorizationService.InviteSummary> list = service.listInvites(roomId, ownerId);
        assertEquals(1, list.size());
        assertNull(list.get(0).maxUses());
        assertEquals(RoomAuthorizationService.InviteStatus.ACTIVE, list.get(0).status());
    }

    @Test
    void editorCannotListOrRevokeWhileOwnerCanListAndIdempotentlyRevoke() {
        UUID inviteId = UUID.randomUUID();
        RoomInvite activeInvite = buildInvite("active-token", 1, 0, false, OffsetDateTime.now().plusHours(10));

        when(roomInviteRepository.findByRoomIdOrderByCreatedAtDesc(roomId)).thenReturn(List.of(activeInvite));
        when(roomInviteRepository.findByIdAndRoomId(inviteId, roomId)).thenReturn(Optional.of(activeInvite));
        when(roomInviteRepository.save(any(RoomInvite.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThrows(AccessDeniedException.class, () -> service.listInvites(roomId, editorId));
        assertThrows(AccessDeniedException.class, () -> service.revokeInvite(roomId, inviteId, editorId));

        List<RoomAuthorizationService.InviteSummary> listed = service.listInvites(roomId, ownerId);
        assertEquals(1, listed.size());
        assertEquals(RoomAuthorizationService.InviteStatus.ACTIVE, listed.get(0).status());

        RoomAuthorizationService.InviteSummary revoked1 = service.revokeInvite(roomId, inviteId, ownerId);
        assertEquals(RoomAuthorizationService.InviteStatus.REVOKED, revoked1.status());

        // Repeated revocation remains safe and idempotent.
        RoomAuthorizationService.InviteSummary revoked2 = service.revokeInvite(roomId, inviteId, ownerId);
        assertEquals(RoomAuthorizationService.InviteStatus.REVOKED, revoked2.status());
    }

    @Test
    void concurrentRedemptionUsesPessimisticLockAndNeverExceedsMaxUses() throws Exception {
        // Verify RoomInviteRepository configures PESSIMISTIC_WRITE row locking for redemption.
        Method lockMethod = RoomInviteRepository.class.getMethod("findByTokenHashForUpdate", String.class);
        Lock lockAnnotation = lockMethod.getAnnotation(Lock.class);
        assertNotNull(lockAnnotation);
        assertEquals(LockModeType.PESSIMISTIC_WRITE, lockAnnotation.value());

        String rawToken = "concurrent-single-use";
        RoomInvite invite = buildInvite(rawToken, 1, 0, false, OffsetDateTime.now().plusHours(1));
        ReentrantLock dbRowLock = new ReentrantLock();

        when(roomInviteRepository.findByTokenHashForUpdate(sha256(rawToken))).thenAnswer(inv -> {
            dbRowLock.lock();
            return Optional.of(invite);
        });
        when(roomInviteRepository.save(any(RoomInvite.class))).thenAnswer(inv -> inv.getArgument(0));

        int threads = 8;
        List<UUID> users = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            UUID u = UUID.randomUUID();
            users.add(u);
            when(roomMemberRepository.findByRoomIdAndUserId(roomId, u)).thenReturn(Optional.empty());
        }

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();

        for (UUID u : users) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    service.acceptInvite(roomId, rawToken, u);
                    successes.incrementAndGet();
                } catch (AccessDeniedException expected) {
                    failures.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    if (dbRowLock.isHeldByCurrentThread()) {
                        dbRowLock.unlock();
                    }
                }
            });
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));

        assertEquals(1, successes.get());
        assertEquals(threads - 1, failures.get());
        assertEquals(1, invite.getUseCount());
    }

    private RoomInvite buildInvite(
            String rawToken,
            Integer maxUses,
            int useCount,
            boolean revoked,
            OffsetDateTime expiresAt) {
        RoomInvite invite = new RoomInvite();
        invite.setRoomId(roomId);
        invite.setTokenHash(sha256(rawToken));
        invite.setRole(RoomRole.EDITOR);
        invite.setCreatedBy(ownerId);
        invite.setMaxUses(maxUses);
        invite.setUseCount(useCount);
        invite.setRevoked(revoked);
        invite.setExpiresAt(expiresAt);
        return invite;
    }

    private static String sha256(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

