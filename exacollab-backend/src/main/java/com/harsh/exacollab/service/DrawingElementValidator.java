package com.harsh.exacollab.service;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Shared strict validation for drawing elements and bounded JSON scene payloads.
 */
public final class DrawingElementValidator {

    public static final Pattern ELEMENT_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,120}$");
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
    private static final int MAX_POINTS_PER_ELEMENT = 20_000;
    private static final int MAX_ELEMENT_KEYS = 64;
    private static final int MAX_TEXT_LENGTH = 20_000;
    private static final int MAX_LABEL_LENGTH = 2_000;
    private static final double MAX_COORDINATE_ABS = 1_000_000.0;

    private DrawingElementValidator() {
    }

    public static boolean isValidElementId(String elementId) {
        return elementId != null && ELEMENT_ID_PATTERN.matcher(elementId).matches();
    }

    public static boolean isSafeKey(String key) {
        if (key == null || !SAFE_KEY_PATTERN.matcher(key).matches()) {
            return false;
        }
        String lowerKey = key.toLowerCase(Locale.ROOT);
        return !(lowerKey.startsWith("on") && lowerKey.length() > 2);
    }

    public static boolean isValidElement(Map<?, ?> element, boolean requireValidId) {
        if (element == null || element.size() > MAX_ELEMENT_KEYS) {
            return false;
        }
        for (Object keyObj : element.keySet()) {
            if (!(keyObj instanceof String key) || !isSafeKey(key)) {
                return false;
            }
        }

        if (requireValidId) {
            Object idObj = element.get("id");
            if (!(idObj instanceof String idStr) || !isValidElementId(idStr)) {
                return false;
            }
        }

        Object versionObj = element.get("version");
        if (versionObj != null) {
            if (!(versionObj instanceof Number num)) {
                return false;
            }
            double d = num.doubleValue();
            if (!Double.isFinite(d) || d < 1 || d > Long.MAX_VALUE - 10_000) {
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

        if (!isOptionalSafeColor(element.get("strokeColor"), true)
                || !isOptionalSafeColor(element.get("backgroundColor"), true)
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

    /**
     * Estimates serialized JSON UTF-8 byte size and enforces a max size + nesting depth
     * without materializing a multi-megabyte JSON string on heap.
     */
    public static int measureBoundedJsonBytes(Object value, int maxBytes, int maxDepth) {
        ByteCounter counter = new ByteCounter(maxBytes, maxDepth);
        counter.visit(value, 0);
        return counter.bytes;
    }

    private static final class ByteCounter {
        private final int maxBytes;
        private final int maxDepth;
        private int bytes;

        private ByteCounter(int maxBytes, int maxDepth) {
            this.maxBytes = maxBytes;
            this.maxDepth = maxDepth;
        }

        private void add(int delta) {
            if (delta < 0 || bytes > maxBytes - delta) {
                throw new IllegalArgumentException("SCENE_SIZE_LIMIT_EXCEEDED");
            }
            bytes += delta;
        }

        private void visit(Object value, int depth) {
            if (depth > maxDepth) {
                throw new IllegalArgumentException("JSON nesting depth exceeds maximum allowed limit");
            }
            if (value == null) {
                add(4); // null
                return;
            }
            if (value instanceof Boolean b) {
                add(b ? 4 : 5);
                return;
            }
            if (value instanceof Number n) {
                if (n instanceof Double d && !Double.isFinite(d)) {
                    throw new IllegalArgumentException("Non-finite number in JSON payload");
                }
                if (n instanceof Float f && !Float.isFinite(f)) {
                    throw new IllegalArgumentException("Non-finite number in JSON payload");
                }
                add(n.toString().length());
                return;
            }
            if (value instanceof String s) {
                add(2 + s.getBytes(StandardCharsets.UTF_8).length);
                return;
            }
            if (value instanceof List<?> list) {
                add(2); // []
                boolean first = true;
                for (Object item : list) {
                    if (!first) add(1);
                    first = false;
                    visit(item, depth + 1);
                }
                return;
            }
            if (value instanceof Map<?, ?> map) {
                add(2); // {}
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) add(1);
                    first = false;
                    String key = String.valueOf(entry.getKey());
                    add(3 + key.getBytes(StandardCharsets.UTF_8).length); // "key":
                    visit(entry.getValue(), depth + 1);
                }
                return;
            }
            add(2 + value.toString().getBytes(StandardCharsets.UTF_8).length);
        }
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
        return value == null || (value instanceof String s && (s.isEmpty() || SAFE_SHORT_TOKEN_PATTERN.matcher(s).matches()));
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

