package com.harsh.exacollab.service;

import com.harsh.exacollab.dto.DrawingDeltaMessage;
import com.harsh.exacollab.entity.RoomState;
import com.harsh.exacollab.repository.RoomRepository;
import com.harsh.exacollab.repository.RoomStateRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class RoomStateService {

    private static final Pattern ROOM_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{3,80}$");
    private static final Pattern ELEMENT_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,120}$");
    private static final Pattern SAFE_COLOR_PATTERN = Pattern.compile("^[#a-zA-Z0-9(),.\\s%-]{1,64}$");
    private static final Pattern SAFE_SHORT_TOKEN_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,32}$");
    private static final Pattern SAFE_KEY_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,64}$");
    private static final Pattern DANGEROUS_FONT_PATTERN = Pattern.compile("[<>\"';=()]|\\bon[a-z]+\\s*=", Pattern.CASE_INSENSITIVE);

    private static final Set<String> ALLOWED_ELEMENT_TYPES = Set.of(
            "rectangle",
            "ellipse",
            "diamond",
            "line",
            "arrow",
            "freedraw",
            "text"
    );
    private static final Set<String> ALLOWED_TEXT_ALIGN = Set.of("left", "center", "right");
    private static final Set<String> ALLOWED_FONT_FAMILIES = Set.of(
            "1",
            "2",
            "3",
            "caveat",
            "virgil",
            "hand-drawn",
            "inter",
            "helvetica",
            "arial",
            "sans-serif",
            "courier",
            "courier new",
            "cascadia",
            "monospace"
    );
    private static final int MAX_FONT_FAMILY_LENGTH = 64;

    private static final int MAX_ELEMENTS_PER_ROOM = 10_000;
    private static final int MAX_DELTA_BATCH_SIZE = 500;
    private static final int MAX_POINTS_PER_ELEMENT = 20_000;
    private static final int MAX_ELEMENT_KEYS = 64;
    private static final int MAX_TEXT_LENGTH = 20_000;
    private static final int MAX_LABEL_LENGTH = 2_000;
    private static final double MAX_COORDINATE_ABS = 1_000_000.0;
    private static final long MAX_INITIAL_VERSION = 1_000_000L;

    private final RoomStateRepository roomStateRepository;
    private final RoomRepository roomRepository;
    private final RoomLockService roomLockService;

    public RoomStateService(
            RoomStateRepository roomStateRepository,
            RoomRepository roomRepository,
            RoomLockService roomLockService) {
        this.roomStateRepository = roomStateRepository;
        this.roomRepository = roomRepository;
        this.roomLockService = roomLockService;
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

        roomStateRepository.createIfMissing(roomId);

        RoomState roomState = roomStateRepository
                .findByRoomIdForUpdate(roomId)
                .orElseThrow(() -> new IllegalStateException("Room state not found: " + roomId));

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

        Map<String, Long> deletionVersions = roomState.getDeletedElementVersions() == null
                ? new HashMap<>()
                : new HashMap<>(roomState.getDeletedElementVersions());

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
                if (!ELEMENT_ID_PATTERN.matcher(elementId).matches()) {
                    continue;
                }

                Object versionValue = incoming.get("version");
                if (!(versionValue instanceof Number)) {
                    continue;
                }

                long incomingVersion = ((Number) versionValue).longValue();
                if (incomingVersion < 1 || incomingVersion > Long.MAX_VALUE - 10_000) {
                    continue;
                }

                Map<String, Object> existing = mergedElements.get(elementId);
                long existingVersion = 0;
                if (existing != null && existing.get("version") instanceof Number) {
                    existingVersion = ((Number) existing.get("version")).longValue();
                }

                long deletedVersion = deletionVersions.getOrDefault(elementId, 0L);

                if (!isValidIncomingElement(incoming)) {
                    restoreAuthoritativeState(elementId, existing, existingVersion, deletedVersion, acceptedUpserts, acceptedDeletions);
                    continue;
                }

                // Prevent creating new elements with absurd initial versions to pin them against edits.
                if (existing == null && deletedVersion == 0) {
                    if (incomingVersion > MAX_INITIAL_VERSION || mergedElements.size() >= MAX_ELEMENTS_PER_ROOM) {
                        continue;
                    }
                }

                boolean requiresLock = existing != null || deletedVersion > 0;
                if (requiresLock && !roomLockService.ownsLock(roomId, elementId, sessionId)) {
                    restoreAuthoritativeState(elementId, existing, existingVersion, deletedVersion, acceptedUpserts, acceptedDeletions);
                    continue;
                }

                if (incomingVersion <= existingVersion || incomingVersion <= deletedVersion) {
                    restoreAuthoritativeState(elementId, existing, existingVersion, deletedVersion, acceptedUpserts, acceptedDeletions);
                    continue;
                }

                Map<String, Object> updated = new HashMap<>(incoming);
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

                if (elementId == null || !ELEMENT_ID_PATTERN.matcher(elementId).matches()
                        || incomingDeletionVersion == null || incomingDeletionVersion < 1) {
                    continue;
                }

                Map<String, Object> existing = mergedElements.get(elementId);
                long existingVersion = 0;
                if (existing != null && existing.get("version") instanceof Number) {
                    existingVersion = ((Number) existing.get("version")).longValue();
                }

                long previousDeletionVersion = deletionVersions.getOrDefault(elementId, 0L);
                boolean requiresLock = existing != null || previousDeletionVersion > 0;
                if (!requiresLock) {
                    continue;
                }

                if (!roomLockService.ownsLock(roomId, elementId, sessionId)) {
                    restoreAuthoritativeState(elementId, existing, existingVersion, previousDeletionVersion, acceptedUpserts, acceptedDeletions);
                    continue;
                }

                if (incomingDeletionVersion <= existingVersion || incomingDeletionVersion <= previousDeletionVersion) {
                    restoreAuthoritativeState(elementId, existing, existingVersion, previousDeletionVersion, acceptedUpserts, acceptedDeletions);
                    continue;
                }

                mergedElements.remove(elementId);
                deletionVersions.put(elementId, incomingDeletionVersion);
                acceptedDeletions.put(elementId, incomingDeletionVersion);
                acceptedUpserts.removeIf(el -> elementId.equals(String.valueOf(el.get("id"))));
                stateModified = true;
            }
        }

        if (stateModified) {
            roomState.setElements(new ArrayList<>(mergedElements.values()));
            roomState.setDeletedElementVersions(deletionVersions);
            roomState.setSender(verifiedSender);
            roomState.setUpdatedAt(OffsetDateTime.now());
            roomStateRepository.save(roomState);
        }

        DrawingDeltaMessage acceptedMessage = new DrawingDeltaMessage();
        acceptedMessage.setSender(verifiedSender);
        acceptedMessage.setUpsertedElements(acceptedUpserts);
        acceptedMessage.setDeletedElementVersions(acceptedDeletions);
        return acceptedMessage;
    }

    private static void restoreAuthoritativeState(
            String elementId,
            Map<String, Object> existing,
            long existingVersion,
            long deletedVersion,
            List<Map<String, Object>> acceptedUpserts,
            Map<String, Long> acceptedDeletions) {
        if (existing != null && existingVersion >= deletedVersion) {
            acceptedUpserts.removeIf(el -> elementId.equals(String.valueOf(el.get("id"))));
            acceptedUpserts.add(new HashMap<>(existing));
        } else if (deletedVersion > 0) {
            acceptedDeletions.put(elementId, deletedVersion);
        }
    }

    /** Validates element types, geometry, styles, points, and text/label bounds before persistence. */
    private static boolean isValidIncomingElement(Map<String, Object> element) {
        if (element.size() > MAX_ELEMENT_KEYS) {
            return false;
        }
        for (String key : element.keySet()) {
            if (key == null || !SAFE_KEY_PATTERN.matcher(key).matches()) {
                return false;
            }
            String lowerKey = key.toLowerCase();
            if (lowerKey.startsWith("on") && lowerKey.length() > 2) {
                return false;
            }
        }

        Object typeObj = element.get("type");
        if (!(typeObj instanceof String type) || !ALLOWED_ELEMENT_TYPES.contains(type)) {
            return false;
        }

        if (!isFiniteInRange(element.get("x"), -MAX_COORDINATE_ABS, MAX_COORDINATE_ABS)
                || !isFiniteInRange(element.get("y"), -MAX_COORDINATE_ABS, MAX_COORDINATE_ABS)
                || !isFiniteInRange(element.get("width"), -MAX_COORDINATE_ABS, MAX_COORDINATE_ABS)
                || !isFiniteInRange(element.get("height"), -MAX_COORDINATE_ABS, MAX_COORDINATE_ABS)) {
            return false;
        }

        if (!isOptionalFiniteInRange(element.get("angle"), -100.0, 100.0)
                || !isOptionalFiniteInRange(element.get("strokeWidth"), 0.0, 200.0)
                || !isOptionalFiniteInRange(element.get("opacity"), 0.0, 100.0)
                || !isOptionalFiniteInRange(element.get("roughness"), 0.0, 10.0)
                || !isOptionalFiniteInRange(element.get("seed"), -1e12, 1e12)
                || !isOptionalFiniteInRange(element.get("fontSize"), 1.0, 1000.0)
                || !isOptionalFiniteInRange(element.get("lineHeight"), 0.2, 20.0)
                || !isOptionalFiniteInRange(element.get("labelFontSize"), 1.0, 1000.0)) {
            return false;
        }

        if (!isValidFontFamily(element.get("fontFamily"))) {
            return false;
        }

        if (!isOptionalSafeColor(element.get("strokeColor"), false)
                || !isOptionalSafeColor(element.get("backgroundColor"), false)
                || !isOptionalSafeColor(element.get("labelColor"), true)) {
            return false;
        }

        if (!isOptionalShortToken(element.get("fillStyle"))
                || !isOptionalShortToken(element.get("strokeStyle"))
                || !isOptionalShortToken(element.get("endArrowhead"))
                || !isOptionalShortToken(element.get("startArrowhead"))) {
            return false;
        }

        if (!isOptionalBoolean(element.get("isDeleted"))
                || !isOptionalBoolean(element.get("isLocked"))
                || !isOptionalBoolean(element.get("isHidden"))) {
            return false;
        }

        Object groupIds = element.get("groupIds");
        if (groupIds != null) {
            if (!(groupIds instanceof List<?> list) || list.size() > 50) {
                return false;
            }
            for (Object gid : list) {
                if (!(gid instanceof String gidStr) || !ELEMENT_ID_PATTERN.matcher(gidStr).matches()) {
                    return false;
                }
            }
        }

        Object textObj = element.get("text");
        if ("text".equals(type)) {
            if (!(textObj instanceof String textStr) || textStr.length() > MAX_TEXT_LENGTH) {
                return false;
            }
            Object textAlignObj = element.get("textAlign");
            if (textAlignObj != null && (!(textAlignObj instanceof String align) || !ALLOWED_TEXT_ALIGN.contains(align))) {
                return false;
            }
        } else if (textObj != null && (!(textObj instanceof String s) || s.length() > MAX_TEXT_LENGTH)) {
            return false;
        }

        Object labelObj = element.get("label");
        if (labelObj != null && (!(labelObj instanceof String lbl) || lbl.length() > MAX_LABEL_LENGTH)) {
            return false;
        }

        Object pointsObj = element.get("points");
        if ("freedraw".equals(type)) {
            if (!isValidPointsList(pointsObj, 1)) {
                return false;
            }
        } else if (pointsObj != null && !isValidPointsList(pointsObj, 1)) {
            return false;
        }

        return true;
    }

    private static boolean isFiniteInRange(Object value, double min, double max) {
        if (!(value instanceof Number num)) {
            return false;
        }
        double d = num.doubleValue();
        return Double.isFinite(d) && d >= min && d <= max;
    }

    private static boolean isOptionalFiniteInRange(Object value, double min, double max) {
        return value == null || isFiniteInRange(value, min, max);
    }

    private static boolean isOptionalSafeColor(Object value, boolean allowEmpty) {
        if (value == null) {
            return true;
        }
        if (!(value instanceof String color)) {
            return false;
        }
        if (allowEmpty && color.isEmpty()) {
            return true;
        }
        return SAFE_COLOR_PATTERN.matcher(color.trim()).matches();
    }

    private static boolean isOptionalShortToken(Object value) {
        return value == null || (value instanceof String s && SAFE_SHORT_TOKEN_PATTERN.matcher(s).matches());
    }

    private static boolean isValidFontFamily(Object value) {
        if (value == null) {
            return true;
        }
        String candidate;
        if (value instanceof String str) {
            candidate = str.trim();
        } else if (value instanceof Integer || value instanceof Long) {
            long preset = ((Number) value).longValue();
            if (preset < 1 || preset > 3) {
                return false;
            }
            candidate = Long.toString(preset);
        } else {
            return false;
        }

        if (candidate.isEmpty() || candidate.length() > MAX_FONT_FAMILY_LENGTH) {
            return false;
        }
        if (DANGEROUS_FONT_PATTERN.matcher(candidate).find()) {
            return false;
        }
        return ALLOWED_FONT_FAMILIES.contains(candidate.toLowerCase(Locale.ROOT));
    }

    private static boolean isOptionalBoolean(Object value) {
        return value == null || value instanceof Boolean;
    }

    private static boolean isValidPointsList(Object pointsObj, int minSize) {
        if (!(pointsObj instanceof List<?> points) || points.size() < minSize || points.size() > MAX_POINTS_PER_ELEMENT) {
            return false;
        }
        for (Object pointObj : points) {
            if (!(pointObj instanceof List<?> pt) || pt.size() < 2) {
                return false;
            }
            if (!isFiniteInRange(pt.get(0), -MAX_COORDINATE_ABS, MAX_COORDINATE_ABS)
                    || !isFiniteInRange(pt.get(1), -MAX_COORDINATE_ABS, MAX_COORDINATE_ABS)) {
                return false;
            }
        }
        return true;
    }
}
