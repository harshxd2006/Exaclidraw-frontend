package com.harsh.exacollab.controller;

import com.harsh.exacollab.dto.DrawingRequest;
import com.harsh.exacollab.entity.Drawing;
import com.harsh.exacollab.security.AuthenticatedUserPrincipal;
import com.harsh.exacollab.security.SecurityUtils;
import com.harsh.exacollab.service.DrawingService;
import com.harsh.exacollab.service.RateLimitService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@RestController
public class DrawingController {

    private final DrawingService drawingService;
    private final RateLimitService rateLimitService;

    public DrawingController(DrawingService drawingService) {
        this(drawingService, new RateLimitService());
    }

    @Autowired
    public DrawingController(DrawingService drawingService, RateLimitService rateLimitService) {
        this.drawingService = drawingService;
        this.rateLimitService = rateLimitService;
    }

    @PostMapping("/api/drawings")
    public ResponseEntity<Drawing> receiveDrawing(
            @Valid @RequestBody DrawingRequest request,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        rateLimitService.checkDrawingSave(user.userId());
        Drawing savedDrawing = drawingService.saveDrawing(request, user.userId());
        return ResponseEntity.status(HttpStatus.CREATED).body(savedDrawing);
    }

    @GetMapping("/api/drawings/{id}")
    public ResponseEntity<Drawing> getDrawingById(
            @PathVariable UUID id,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        Optional<Drawing> drawing = drawingService.getDrawingByIdForUser(id, user.userId());
        return drawing.map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PutMapping("/api/drawings/{id}")
    public ResponseEntity<Drawing> updateDrawing(
            @PathVariable UUID id,
            @Valid @RequestBody DrawingRequest request,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        rateLimitService.checkDrawingSave(user.userId());
        Optional<Drawing> updatedDrawing = drawingService.updateDrawingForUser(id, request, user.userId());
        return updatedDrawing.map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @DeleteMapping("/api/drawings/{id}")
    public ResponseEntity<Void> deleteDrawing(
            @PathVariable UUID id,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        boolean deleted = drawingService.deleteDrawingForUser(id, user.userId());
        if (!deleted) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/drawings")
    public ResponseEntity<List<Drawing>> getAllDrawings(Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        return ResponseEntity.ok(drawingService.getDrawingsForUser(user.userId()));
    }
}
