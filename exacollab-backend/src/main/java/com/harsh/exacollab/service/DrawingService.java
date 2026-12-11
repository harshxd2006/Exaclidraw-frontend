package com.harsh.exacollab.service;

import com.harsh.exacollab.dto.DrawingRequest;
import com.harsh.exacollab.entity.Drawing;
import com.harsh.exacollab.repository.DrawingRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class DrawingService {

    private final DrawingRepository drawingRepository;

    public DrawingService(DrawingRepository drawingRepository) {
        this.drawingRepository = drawingRepository;
    }

    public Drawing saveDrawing(DrawingRequest request, UUID ownerId) {
        if (ownerId == null) {
            throw new AccessDeniedException("Owner is required");
        }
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
}
