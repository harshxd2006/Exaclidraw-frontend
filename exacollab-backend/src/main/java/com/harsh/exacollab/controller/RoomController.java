package com.harsh.exacollab.controller;

import com.harsh.exacollab.dto.AcceptInviteRequest;
import com.harsh.exacollab.dto.AddRoomMemberRequest;
import com.harsh.exacollab.dto.CreateInviteRequest;
import com.harsh.exacollab.dto.CreateRoomRequest;
import com.harsh.exacollab.dto.UpdateMemberRoleRequest;
import com.harsh.exacollab.entity.Room;
import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.entity.RoomRole;
import com.harsh.exacollab.repository.RoomRepository;
import com.harsh.exacollab.security.AuthenticatedUserPrincipal;
import com.harsh.exacollab.security.SecurityUtils;
import com.harsh.exacollab.service.RateLimitService;
import com.harsh.exacollab.service.RoomAuthorizationService;
import jakarta.servlet.http.HttpServletRequest;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/rooms")
public class RoomController {

    private final RoomAuthorizationService roomAuthorizationService;
    private final RoomRepository roomRepository;
    private final RateLimitService rateLimitService;

    public RoomController(
            RoomAuthorizationService roomAuthorizationService,
            RoomRepository roomRepository) {
        this(roomAuthorizationService, roomRepository, new RateLimitService());
    }

    @Autowired
    public RoomController(
            RoomAuthorizationService roomAuthorizationService,
            RoomRepository roomRepository,
            RateLimitService rateLimitService) {
        this.roomAuthorizationService = roomAuthorizationService;
        this.roomRepository = roomRepository;
        this.rateLimitService = rateLimitService;
    }

    @PostMapping
    public ResponseEntity<RoomSummaryResponse> createRoom(
            @Valid @RequestBody CreateRoomRequest request,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        RoomAuthorizationService.RoomWithRole created =
                roomAuthorizationService.createRoom(request.getName(), user.userId());
        return ResponseEntity.status(HttpStatus.CREATED).body(toSummary(created));
    }

    @GetMapping
    public ResponseEntity<List<RoomSummaryResponse>> listMyRooms(Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        List<RoomSummaryResponse> rooms = roomAuthorizationService.listRoomsForUser(user.userId())
                .stream()
                .map(RoomController::toSummary)
                .toList();
        return ResponseEntity.ok(rooms);
    }

    @GetMapping("/{roomId}")
    public ResponseEntity<RoomSummaryResponse> getRoom(
            @PathVariable String roomId,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        RoomMember membership = roomAuthorizationService.requireMembership(roomId, user.userId());
        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("Room not found"));
        return ResponseEntity.ok(new RoomSummaryResponse(
                room.getId(),
                room.getName(),
                room.getOwnerId(),
                room.isPrivate(),
                membership.getRole(),
                room.getCreatedAt()
        ));
    }

    @GetMapping("/{roomId}/members")
    public ResponseEntity<List<RoomAuthorizationService.MemberSummary>> listMembers(
            @PathVariable String roomId,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        return ResponseEntity.ok(roomAuthorizationService.listMembers(roomId, user.userId()));
    }

    @PostMapping("/{roomId}/members")
    public ResponseEntity<RoomAuthorizationService.MemberSummary> addMember(
            @PathVariable String roomId,
            @Valid @RequestBody AddRoomMemberRequest request,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        RoomAuthorizationService.MemberSummary added = roomAuthorizationService.addMemberByUsername(
                roomId,
                user.userId(),
                request.getUsername(),
                request.getRole()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(added);
    }

    @PutMapping("/{roomId}/members/{targetUserId}")
    public ResponseEntity<RoomAuthorizationService.MemberSummary> updateMemberRole(
            @PathVariable String roomId,
            @PathVariable UUID targetUserId,
            @Valid @RequestBody UpdateMemberRoleRequest request,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        RoomAuthorizationService.MemberSummary updated = roomAuthorizationService.updateMemberRole(
                roomId,
                user.userId(),
                targetUserId,
                request.getRole()
        );
        return ResponseEntity.ok(updated);
    }

    @DeleteMapping("/{roomId}/members/{targetUserId}")
    public ResponseEntity<Void> removeMember(
            @PathVariable String roomId,
            @PathVariable UUID targetUserId,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        roomAuthorizationService.removeMember(roomId, user.userId(), targetUserId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{roomId}/invites")
    public ResponseEntity<RoomAuthorizationService.CreatedInvite> createInvite(
            @PathVariable String roomId,
            @Valid @RequestBody(required = false) CreateInviteRequest request,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        rateLimitService.checkInviteCreate(user.userId());
        int expiresInHours = request != null ? request.getExpiresInHours() : 24;
        Integer maxUses = (request != null && request.getMaxUses() != null) ? request.getMaxUses() : 1;
        RoomAuthorizationService.CreatedInvite invite = roomAuthorizationService.createInvite(
                roomId,
                user.userId(),
                expiresInHours,
                maxUses
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(invite);
    }

    @GetMapping("/{roomId}/invites")
    public ResponseEntity<List<RoomAuthorizationService.InviteSummary>> listInvites(
            @PathVariable String roomId,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        return ResponseEntity.ok(roomAuthorizationService.listInvites(roomId, user.userId()));
    }

    @DeleteMapping("/{roomId}/invites/{inviteId}")
    public ResponseEntity<RoomAuthorizationService.InviteSummary> revokeInvite(
            @PathVariable String roomId,
            @PathVariable UUID inviteId,
            Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        return ResponseEntity.ok(roomAuthorizationService.revokeInvite(roomId, inviteId, user.userId()));
    }

    @PostMapping("/invites/accept")
    public ResponseEntity<RoomSummaryResponse> acceptInvite(
            @Valid @RequestBody AcceptInviteRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        rateLimitService.checkInviteAccept(user.userId(), httpRequest);
        RoomAuthorizationService.RoomWithRole joined = roomAuthorizationService.acceptInvite(
                request.getRoomId().trim(),
                request.getInviteToken(),
                user.userId()
        );
        return ResponseEntity.ok(toSummary(joined));
    }

    private static RoomSummaryResponse toSummary(RoomAuthorizationService.RoomWithRole item) {
        Room room = item.room();
        return new RoomSummaryResponse(
                room.getId(),
                room.getName(),
                room.getOwnerId(),
                room.isPrivate(),
                item.role(),
                room.getCreatedAt()
        );
    }

    public record RoomSummaryResponse(
            String id,
            String name,
            UUID ownerId,
            boolean isPrivate,
            RoomRole role,
            OffsetDateTime createdAt) {
    }
}

