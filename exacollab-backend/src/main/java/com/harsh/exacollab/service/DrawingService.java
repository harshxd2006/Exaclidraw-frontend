package com.harsh.exacollab.service;

import com.harsh.exacollab.dto.DrawingRequest;
import com.harsh.exacollab.entity.Drawing;
import com.harsh.exacollab.exception.PayloadTooLargeException;
import com.harsh.exacollab.repository.DrawingRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class DrawingService {

    private static final int DEFAULT_MAX_SCENE_BYTES = 1_048_576;
    private static final int DEFAULT_MAX_ELEMENTS = 10_000;
    private static final int MAX_SCENE_KEYS = 32;
    private static final int MAX_JSON_DEPTH = 16;

    private final DrawingRepository drawingRepository;
    private final int maxSceneBytes;
    private final int maxElements;

    public DrawingService(DrawingRepository drawingRepository) {
        this(drawingRepository, DEFAULT_MAX_SCENE_BYTES, DEFAULT_MAX_ELEMENTS);
    }

    @Autowired
    public DrawingService(
            DrawingRepository drawingRepository,
            @Value("${app.drawing.max-scene-bytes:1048576}") int maxSceneBytes,
            @Value("${app.drawing.max-elements:10000}") int maxElements) {
        this.drawingRepository = drawingRepository;
        this.maxSceneBytes = Math.max(1024, maxSceneBytes);
        this.maxElements = Math.max(1, maxElements);
    }

    public Drawing saveDrawing(DrawingRequest request, UUID ownerId) {
        if (ownerId == null) {
            throw new AccessDeniedException("Owner is required");
        }
        validateSceneData(request != null ? request.getSceneData() : null);

        Drawing drawing = new Drawing();
        drawing.setOwnerId(ownerId);
        drawing.setTitle(request.getTitle().trim());
        drawing.setSceneData(request.getSceneData());
        return drawingRepository.save(drawing);
    }

    public Optional<Drawing> getDrawingByIdForUser(UUID id, UUID userId) {
        Optional<Drawing> existing = drawingRepository.findById(id);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        Drawing drawing = existing.get();
        if (drawing.getOwnerId() == null || !drawing.getOwnerId().equals(userId)) {
            throw new AccessDeniedException("Not authorized to access this drawing");
        }
        return Optional.of(drawing);
    }

    public Optional<Drawing> updateDrawingForUser(UUID id, DrawingRequest request, UUID userId) {
        Optional<Drawing> existingDrawing = drawingRepository.findById(id);
        if (existingDrawing.isEmpty()) {
            return Optional.empty();
        }

        Drawing drawing = existingDrawing.get();
        if (drawing.getOwnerId() == null || !drawing.getOwnerId().equals(userId)) {
            throw new AccessDeniedException("Not authorized to modify this drawing");
        }

        validateSceneData(request != null ? request.getSceneData() : null);

        drawing.setTitle(request.getTitle().trim());
        drawing.setSceneData(request.getSceneData());
        return Optional.of(drawingRepository.save(drawing));
    }

    public boolean deleteDrawingForUser(UUID id, UUID userId) {
        Optional<Drawing> existingDrawing = drawingRepository.findById(id);
        if (existingDrawing.isEmpty()) {
            return false;
        }
        Drawing drawing = existingDrawing.get();
        if (drawing.getOwnerId() == null || !drawing.getOwnerId().equals(userId)) {
            throw new AccessDeniedException("Not authorized to delete this drawing");
        }
        drawingRepository.deleteById(id);
        return true;
    }

    public List<Drawing> getDrawingsForUser(UUID userId) {
        return drawingRepository.findByOwnerId(userId);
    }

    public void validateSceneData(Map<String, Object> sceneData) {
        if (sceneData == null) {
            throw new IllegalArgumentException("Drawing sceneData is required");
        }
        if (sceneData.size() > MAX_SCENE_KEYS) {
            throw new IllegalArgumentException("Drawing sceneData exceeds maximum allowed keys");
        }
        for (String key : sceneData.keySet()) {
            if (!DrawingElementValidator.isSafeKey(key)) {
                throw new IllegalArgumentException("Drawing sceneData contains invalid key");
            }
        }

        try {
            DrawingElementValidator.measureBoundedJsonBytes(sceneData, maxSceneBytes, MAX_JSON_DEPTH);
        } catch (IllegalArgumentException ex) {
            if ("SCENE_SIZE_LIMIT_EXCEEDED".equals(ex.getMessage())) {
                throw new PayloadTooLargeException("Drawing sceneData exceeds maximum allowed size of " + maxSceneBytes + " bytes");
            }
            throw ex;
        }

        Object appStateObj = sceneData.get("appState");
        if (appStateObj != null) {
            if (!(appStateObj instanceof Map<?, ?> appStateMap) || appStateMap.size() > MAX_SCENE_KEYS) {
                throw new IllegalArgumentException("Invalid drawing appState payload");
            }
            for (Object keyObj : appStateMap.keySet()) {
                if (!(keyObj instanceof String key) || !DrawingElementValidator.isSafeKey(key)) {
                    throw new IllegalArgumentException("Drawing appState contains invalid key");
                }
            }
        }

        Object elementsObj = sceneData.get("elements");
        if (elementsObj != null) {
            if (!(elementsObj instanceof List<?> elements)) {
                throw new IllegalArgumentException("Drawing elements must be a list");
            }
            if (elements.size() > maxElements) {
                throw new PayloadTooLargeException("Drawing exceeds maximum element count of " + maxElements);
            }
            for (Object item : elements) {
                if (!(item instanceof Map<?, ?> elementMap)
                        || !DrawingElementValidator.isValidElement(elementMap, true)) {
                    throw new IllegalArgumentException("Drawing contains invalid element data");
                }
            }
        }
    }
}
