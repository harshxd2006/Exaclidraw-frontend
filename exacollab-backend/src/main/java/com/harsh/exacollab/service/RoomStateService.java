package com.harsh.exacollab.service;

import com.harsh.exacollab.dto.DrawingDeltaMessage;
import com.harsh.exacollab.entity.RoomState;
import com.harsh.exacollab.repository.RoomRepository;
import com.harsh.exacollab.repository.RoomStateRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
public class RoomStateService {

    private static final Logger log = LoggerFactory.getLogger(RoomStateService.class);

    private static final Pattern ROOM_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{3,80}$");
    private static final String TOMBSTONE_META_PREFIX = "__meta:";
    public static final String TOMBSTONE_FLOOR_KEY = "__meta:floor";

    private static final int DEFAULT_MAX_ELEMENTS_PER_ROOM = 10_000;
    private static final int DEFAULT_MAX_TOMBSTONES_PER_ROOM = 5_000;
    private static final long DEFAULT_MAX_INITIAL_VERSION = 100L;
    private static final long DEFAULT_MAX_VERSION_JUMP = 1_000L;
    private static final int MAX_DELTA_BATCH_SIZE = 500;
    private static final int MAX_TRACKED_BLOOM_ROOMS = 2_000;

    private final RoomStateRepository roomStateRepository;
    private final RoomRepository roomRepository;
    private final RoomLockService roomLockService;
    private final int maxElementsPerRoom;
    private final int maxTombstonesPerRoom;
    private final long maxInitialVersion;
    private final long maxVersionJump;

    // Bounded in-memory LRU cache backed by durable RoomState.evictedTombstoneBloom persistence.
    private final Map<String, CachedBloom> evictedTombstoneBlooms = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedBloom> eldest) {
                    return size() > MAX_TRACKED_BLOOM_ROOMS;
                }
            }
    );

    public RoomStateService(
            RoomStateRepository roomStateRepository,
            RoomRepository roomRepository,
            RoomLockService roomLockService) {
        this(
                roomStateRepository,
                roomRepository,
                roomLockService,
                DEFAULT_MAX_ELEMENTS_PER_ROOM,
                DEFAULT_MAX_TOMBSTONES_PER_ROOM,
                DEFAULT_MAX_INITIAL_VERSION,
                DEFAULT_MAX_VERSION_JUMP
        );
    }

    @Autowired
    public RoomStateService(
            RoomStateRepository roomStateRepository,
            RoomRepository roomRepository,
            RoomLockService roomLockService,
            @Value("${app.room.max-elements:10000}") int maxElementsPerRoom,
            @Value("${app.room.max-tombstones:5000}") int maxTombstonesPerRoom,
            @Value("${app.room.max-initial-version:100}") long maxInitialVersion,
            @Value("${app.room.max-version-jump:1000}") long maxVersionJump) {
        this.roomStateRepository = roomStateRepository;
        this.roomRepository = roomRepository;
        this.roomLockService = roomLockService;
        this.maxElementsPerRoom = Math.max(1, maxElementsPerRoom);
        this.maxTombstonesPerRoom = Math.max(1, maxTombstonesPerRoom);
        this.maxInitialVersion = Math.max(1L, maxInitialVersion);
        this.maxVersionJump = Math.max(1L, maxVersionJump);
    }

    public Optional<RoomState> getRoomState(String roomId) {
        if (roomId == null || !ROOM_ID_PATTERN.matcher(roomId).matches()) {
            return Optional.empty();
        }
        return roomStateRepository.findById(roomId);
    }

    @Transactional
    public DrawingDeltaMessage mergeRoomDelta(
            String roomId,
            String sessionId,
            String verifiedSender,
            DrawingDeltaMessage message) {

        if (roomId == null || !ROOM_ID_PATTERN.matcher(roomId).matches()) {
            throw new IllegalArgumentException("Invalid room ID format");
        }
        if (!roomRepository.existsById(roomId)) {
            throw new AccessDeniedException("Room does not exist");
        }
        if (message == null) {
            DrawingDeltaMessage empty = new DrawingDeltaMessage();
            empty.setSender(verifiedSender);
            empty.setUpsertedElements(List.of());
            empty.setDeletedElementVersions(Map.of());
            return empty;
        }

        roomStateRepository.createIfMissing(roomId);

        RoomState roomState = roomStateRepository
                .findByRoomIdForUpdate(roomId)
                .orElseThrow(() -> new IllegalStateException("Room state not found: " + roomId));

        String persistedBloomEncoded = roomState.getEvictedTombstoneBloom();
        EvictedTombstoneBloom roomBloom = getOrLoadRoomBloom(roomId, persistedBloomEncoded);

        Map<String, Map<String, Object>> mergedElements = new LinkedHashMap<>();
        if (roomState.getElements() != null) {
            for (Map<String, Object> element : roomState.getElements()) {
                if (element == null || element.get("id") == null) {
                    continue;
                }
                String elementId = element.get("id").toString();
                mergedElements.put(elementId, new HashMap<>(element));
            }
        }

        Map<String, Long> persistedMap = roomState.getDeletedElementVersions() == null
                ? new HashMap<>()
                : new HashMap<>(roomState.getDeletedElementVersions());

        long floorVersion = Math.max(0L, persistedMap.getOrDefault(TOMBSTONE_FLOOR_KEY, 0L));
        Map<String, Long> tombstones = new HashMap<>();
        for (Map.Entry<String, Long> entry : persistedMap.entrySet()) {
            String key = entry.getKey();
            Long val = entry.getValue();
            if (key != null && !key.startsWith(TOMBSTONE_META_PREFIX) && val != null && val > 0L) {
                tombstones.put(key, val);
            }
        }

        List<Map<String, Object>> acceptedUpserts = new ArrayList<>();
        Map<String, Long> acceptedDeletions = new HashMap<>();
        boolean stateModified = false;

        if (message.getUpsertedElements() != null) {
            if (message.getUpsertedElements().size() > MAX_DELTA_BATCH_SIZE) {
                throw new IllegalArgumentException("Too many elements in single delta batch");
            }

            for (Map<String, Object> incoming : message.getUpsertedElements()) {
                if (incoming == null || incoming.get("id") == null) {
                    continue;
                }

                String elementId = incoming.get("id").toString();
                if (!DrawingElementValidator.isValidElementId(elementId)) {
                    continue;
                }

                Object versionValue = incoming.get("version");
                if (!(versionValue instanceof Number num)) {
                    continue;
                }
                double rawVersionDouble = num.doubleValue();
                if (!Double.isFinite(rawVersionDouble) || rawVersionDouble < 1.0) {
                    continue;
                }
                long incomingVersion = num.longValue();
                if (incomingVersion < 1L || incomingVersion > Long.MAX_VALUE - 10_000L) {
                    Map<String, Object> existing = mergedElements.get(elementId);
                    long existingVersion = extractVersion(existing);
                    long deletedVersion = tombstones.getOrDefault(elementId, 0L);
                    restoreAuthoritativeState(elementId, existing, existingVersion, deletedVersion, floorVersion, acceptedUpserts, acceptedDeletions);
                    continue;
                }

                Map<String, Object> existing = mergedElements.get(elementId);
                long existingVersion = extractVersion(existing);
                long deletedVersion = tombstones.getOrDefault(elementId, 0L);
                boolean isEvictedTombstone = existing == null
                        && deletedVersion == 0L
                        && floorVersion > 0L
                        && roomBloom.mightContain(elementId);

                if (!DrawingElementValidator.isValidElement(incoming, false)) {
                    log.warn("[Delta] Rejected invalid element {} in room {} (type={})",
                            elementId, roomId, incoming.get("type"));
                    restoreAuthoritativeState(elementId, existing, existingVersion, deletedVersion, floorVersion, acceptedUpserts, acceptedDeletions);
                    continue;
                }

                if (existing == null && deletedVersion == 0L) {
                    // Stale update for an evicted tombstone (or multi-version stale replay <= floorVersion) cannot resurrect it.
                    if (floorVersion > 0L && incomingVersion <= floorVersion && (isEvictedTombstone || incomingVersion > 1L)) {
                        acceptedDeletions.put(elementId, floorVersion);
                        continue;
                    }

                    if (isEvictedTombstone) {
                        // Legitimate recovery after tombstone compaction requires lock ownership & bounded version step.
                        if (!roomLockService.ownsLock(roomId, elementId, sessionId)) {
                            acceptedDeletions.put(elementId, floorVersion);
                            continue;
                        }
                        if (incomingVersion - floorVersion > maxVersionJump) {
                            log.warn("[Version] Rejected excessive recovery version jump for {} in room {}: {} (floor={})",
                                    elementId, roomId, incomingVersion, floorVersion);
                            acceptedDeletions.put(elementId, floorVersion);
                            continue;
                        }
                    } else {
                        if (incomingVersion > maxInitialVersion || mergedElements.size() >= maxElementsPerRoom) {
                            log.warn("[Limits] Rejected new element {} in room {}: incomingVersion={} elements={}",
                                    elementId, roomId, incomingVersion, mergedElements.size());
                            continue;
                        }
                    }
                } else {
                    if (!roomLockService.ownsLock(roomId, elementId, sessionId)) {
                        log.warn("[Delta] Rejected update for {} in room {} — session {} does not own lock",
                                elementId, roomId, sessionId);
                        restoreAuthoritativeState(elementId, existing, existingVersion, deletedVersion, floorVersion, acceptedUpserts, acceptedDeletions);
                        continue;
                    }

                    long baseVersion = Math.max(existingVersion, deletedVersion);
                    if (incomingVersion <= baseVersion) {
                        restoreAuthoritativeState(elementId, existing, existingVersion, deletedVersion, floorVersion, acceptedUpserts, acceptedDeletions);
                        continue;
                    }

                    if (incomingVersion - baseVersion > maxVersionJump) {
                        log.warn("[Version] Rejected excessive version jump for {} in room {}: {} -> {}",
                                elementId, roomId, baseVersion, incomingVersion);
                        restoreAuthoritativeState(elementId, existing, existingVersion, deletedVersion, floorVersion, acceptedUpserts, acceptedDeletions);
                        continue;
                    }
                }

                Map<String, Object> updated = new HashMap<>(incoming);
                updated.put("version", incomingVersion);
                mergedElements.put(elementId, updated);
                acceptedUpserts.add(updated);
                stateModified = true;
            }
        }

        if (message.getDeletedElementVersions() != null) {
            if (message.getDeletedElementVersions().size() > MAX_DELTA_BATCH_SIZE) {
                throw new IllegalArgumentException("Too many deletions in single delta batch");
            }

            for (Map.Entry<String, Long> deletion : message.getDeletedElementVersions().entrySet()) {
                String elementId = deletion.getKey();
                Long incomingDeletionVersion = deletion.getValue();

                if (!DrawingElementValidator.isValidElementId(elementId)
                        || incomingDeletionVersion == null
                        || incomingDeletionVersion < 1L) {
                    continue;
                }

                Map<String, Object> existing = mergedElements.get(elementId);
                long existingVersion = extractVersion(existing);
                long previousDeletionVersion = tombstones.getOrDefault(elementId, 0L);
                boolean isEvictedTombstone = existing == null
                        && previousDeletionVersion == 0L
                        && floorVersion > 0L
                        && roomBloom.mightContain(elementId);

                boolean requiresLock = existing != null || previousDeletionVersion > 0L || isEvictedTombstone;
                if (!requiresLock) {
                    continue;
                }

                if (!roomLockService.ownsLock(roomId, elementId, sessionId)) {
                    restoreAuthoritativeState(elementId, existing, existingVersion, previousDeletionVersion, floorVersion, acceptedUpserts, acceptedDeletions);
                    continue;
                }

                long baseVersion = Math.max(existingVersion, Math.max(previousDeletionVersion, isEvictedTombstone ? floorVersion : 0L));
                if (incomingDeletionVersion > Long.MAX_VALUE - 10_000L
                        || incomingDeletionVersion <= baseVersion
                        || incomingDeletionVersion - baseVersion > maxVersionJump) {
                    if (incomingDeletionVersion - baseVersion > maxVersionJump || incomingDeletionVersion > Long.MAX_VALUE - 10_000L) {
                        log.warn("[Version] Rejected excessive deletion version jump for {} in room {}: {} -> {}",
                                elementId, roomId, baseVersion, incomingDeletionVersion);
                    }
                    restoreAuthoritativeState(elementId, existing, existingVersion, previousDeletionVersion, floorVersion, acceptedUpserts, acceptedDeletions);
                    continue;
                }

                mergedElements.remove(elementId);
                tombstones.put(elementId, incomingDeletionVersion);
                acceptedDeletions.put(elementId, incomingDeletionVersion);
                acceptedUpserts.removeIf(el -> elementId.equals(String.valueOf(el.get("id"))));
                stateModified = true;
            }
        }

        EvictedTombstoneBloom workingBloom = roomBloom.copy();
        CompactionResult compaction = compactTombstonesIfNeeded(workingBloom, tombstones, floorVersion);
        if (compaction.compacted()) {
            stateModified = true;
        }

        if (stateModified) {
            Map<String, Long> persistedTombstones = new HashMap<>(tombstones);
            if (compaction.floorVersion() > 0L && maxTombstonesPerRoom >= 2) {
                persistedTombstones.put(TOMBSTONE_FLOOR_KEY, compaction.floorVersion());
            }
            String nextBloomEncoded = compaction.compacted() ? workingBloom.encode() : persistedBloomEncoded;
            roomState.setElements(new ArrayList<>(mergedElements.values()));
            roomState.setDeletedElementVersions(persistedTombstones);
            roomState.setEvictedTombstoneBloom(nextBloomEncoded);
            roomState.setSender(verifiedSender);
            roomState.setUpdatedAt(OffsetDateTime.now());
            roomStateRepository.save(roomState);
            if (compaction.compacted()) {
                evictedTombstoneBlooms.put(roomId, new CachedBloom(nextBloomEncoded, workingBloom));
            }
        }

        DrawingDeltaMessage acceptedMessage = new DrawingDeltaMessage();
        acceptedMessage.setSender(verifiedSender);
        acceptedMessage.setUpsertedElements(acceptedUpserts);
        acceptedMessage.setDeletedElementVersions(acceptedDeletions);
        return acceptedMessage;
    }

    private CompactionResult compactTombstonesIfNeeded(
            EvictedTombstoneBloom workingBloom,
            Map<String, Long> tombstones,
            long floorVersion) {
        int reservedFloorSlot = (floorVersion > 0L && maxTombstonesPerRoom >= 2) ? 1 : 0;
        int maxRealTombstones = Math.max(0, maxTombstonesPerRoom - reservedFloorSlot);
        if (tombstones.size() <= maxRealTombstones) {
            return new CompactionResult(floorVersion, false);
        }

        List<Map.Entry<String, Long>> sorted = new ArrayList<>(tombstones.entrySet());
        sorted.sort(Comparator.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue)
                .thenComparing(Map.Entry::getKey));

        long nextFloor = floorVersion;
        int targetSize = (maxTombstonesPerRoom >= 2) ? (maxTombstonesPerRoom - 1) : maxTombstonesPerRoom;
        int evictCount = Math.max(0, tombstones.size() - targetSize);

        for (int i = 0; i < evictCount; i++) {
            Map.Entry<String, Long> victim = sorted.get(i);
            tombstones.remove(victim.getKey());
            nextFloor = Math.max(nextFloor, victim.getValue());
            workingBloom.add(victim.getKey());
        }

        return new CompactionResult(nextFloor, evictCount > 0);
    }

    private EvictedTombstoneBloom getOrLoadRoomBloom(String roomId, String persistedEncoded) {
        CachedBloom cached = evictedTombstoneBlooms.get(roomId);
        if (cached != null && Objects.equals(cached.encoded(), persistedEncoded)) {
            return cached.bloom();
        }
        EvictedTombstoneBloom decoded = EvictedTombstoneBloom.decode(persistedEncoded);
        evictedTombstoneBlooms.put(roomId, new CachedBloom(persistedEncoded, decoded));
        return decoded;
    }

    /** Clears only the in-memory Bloom cache while preserving durable DB state. */
    public void clearInMemoryBloomCache() {
        evictedTombstoneBlooms.clear();
    }

    private static long extractVersion(Map<String, Object> existing) {
        if (existing != null && existing.get("version") instanceof Number num) {
            return num.longValue();
        }
        return 0L;
    }

    private static void restoreAuthoritativeState(
            String elementId,
            Map<String, Object> existing,
            long existingVersion,
            long deletedVersion,
            long floorVersion,
            List<Map<String, Object>> acceptedUpserts,
            Map<String, Long> acceptedDeletions) {
        if (existing != null && existingVersion >= deletedVersion) {
            acceptedUpserts.removeIf(el -> elementId.equals(String.valueOf(el.get("id"))));
            acceptedUpserts.add(new HashMap<>(existing));
        } else if (deletedVersion > 0L) {
            acceptedDeletions.put(elementId, deletedVersion);
        } else if (floorVersion > 0L) {
            acceptedDeletions.put(elementId, floorVersion);
        }
    }

    private record CompactionResult(long floorVersion, boolean compacted) {
    }

    private record CachedBloom(String encoded, EvictedTombstoneBloom bloom) {
    }

    /** Fixed-size 65,536-bit (8 KiB max) durable per-room Bloom tracker for evicted tombstones. */
    private static final class EvictedTombstoneBloom {
        private static final int BIT_SIZE = 65_536;
        private static final int MAX_BYTES = BIT_SIZE / 8;
        private static final int HASH_COUNT = 4;
        private final BitSet bits;

        EvictedTombstoneBloom() {
            this.bits = new BitSet(BIT_SIZE);
        }

        private EvictedTombstoneBloom(BitSet bits) {
            this.bits = (BitSet) bits.clone();
        }

        EvictedTombstoneBloom copy() {
            return new EvictedTombstoneBloom(this.bits);
        }

        void add(String elementId) {
            for (int seed = 0; seed < HASH_COUNT; seed++) {
                bits.set(hashBit(elementId, seed));
            }
        }

        boolean mightContain(String elementId) {
            if (bits.isEmpty()) {
                return false;
            }
            for (int seed = 0; seed < HASH_COUNT; seed++) {
                if (!bits.get(hashBit(elementId, seed))) {
                    return false;
                }
            }
            return true;
        }

        String encode() {
            if (bits.isEmpty()) {
                return null;
            }
            byte[] raw = bits.toByteArray();
            if (raw.length > MAX_BYTES) {
                raw = Arrays.copyOf(raw, MAX_BYTES);
            }
            return Base64.getEncoder().encodeToString(raw);
        }

        static EvictedTombstoneBloom decode(String encoded) {
            if (encoded == null || encoded.isBlank()) {
                return new EvictedTombstoneBloom();
            }
            try {
                byte[] raw = Base64.getDecoder().decode(encoded);
                if (raw.length > MAX_BYTES) {
                    raw = Arrays.copyOf(raw, MAX_BYTES);
                }
                return new EvictedTombstoneBloom(BitSet.valueOf(raw));
            } catch (IllegalArgumentException ex) {
                log.warn("[TombstoneBloom] Ignoring malformed persisted bloom payload: {}", ex.getMessage());
                return new EvictedTombstoneBloom();
            }
        }

        private static int hashBit(String elementId, int seed) {
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                digest.update((byte) seed);
                byte[] hash = digest.digest(elementId.getBytes(StandardCharsets.UTF_8));
                int val = ((hash[0] & 0xFF) << 24)
                        | ((hash[1] & 0xFF) << 16)
                        | ((hash[2] & 0xFF) << 8)
                        | (hash[3] & 0xFF);
                return Math.floorMod(val, BIT_SIZE);
            } catch (NoSuchAlgorithmException e) {
                return Math.floorMod((elementId.hashCode() * 31 + seed), BIT_SIZE);
            }
        }
    }
}
