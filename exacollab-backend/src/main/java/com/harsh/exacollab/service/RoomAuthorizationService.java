package com.harsh.exacollab.service;

import com.harsh.exacollab.entity.Room;
import com.harsh.exacollab.entity.RoomInvite;
import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.entity.RoomRole;
import com.harsh.exacollab.entity.User;
import com.harsh.exacollab.repository.RoomInviteRepository;
import com.harsh.exacollab.repository.RoomMemberRepository;
import com.harsh.exacollab.repository.RoomRepository;
import com.harsh.exacollab.repository.RoomStateRepository;
import com.harsh.exacollab.repository.UserRepository;
import com.harsh.exacollab.security.WsSessionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class RoomAuthorizationService {

    private static final Logger log = LoggerFactory.getLogger(RoomAuthorizationService.class);
    private static final Pattern ROOM_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{3,80}$");

    private final RoomRepository roomRepository;
    private final RoomMemberRepository roomMemberRepository;
    private final RoomInviteRepository roomInviteRepository;
    private final UserRepository userRepository;
    private final RoomStateRepository roomStateRepository;
    private final WsSessionRegistry wsSessionRegistry;
    private final ApplicationEventPublisher eventPublisher;
    private final SecureRandom secureRandom = new SecureRandom();

    public RoomAuthorizationService(
            RoomRepository roomRepository,
            RoomMemberRepository roomMemberRepository,
            RoomInviteRepository roomInviteRepository,
            UserRepository userRepository,
            RoomStateRepository roomStateRepository,
            WsSessionRegistry wsSessionRegistry,
            ApplicationEventPublisher eventPublisher) {
        this.roomRepository = roomRepository;
        this.roomMemberRepository = roomMemberRepository;
        this.roomInviteRepository = roomInviteRepository;
        this.userRepository = userRepository;
        this.roomStateRepository = roomStateRepository;
        this.wsSessionRegistry = wsSessionRegistry;
        this.eventPublisher = eventPublisher;
    }

    public boolean isValidRoomId(String roomId) {
        return roomId != null && ROOM_ID_PATTERN.matcher(roomId).matches();
    }

    public void validateRoomId(String roomId) {
        if (!isValidRoomId(roomId)) {
            throw new IllegalArgumentException("Invalid room ID format");
        }
    }

    public boolean isMember(String roomId, UUID userId) {
        if (!isValidRoomId(roomId) || userId == null) {
            return false;
        }
        return roomMemberRepository.existsByRoomIdAndUserId(roomId, userId);
    }

    public Optional<RoomMember> getMembership(String roomId, UUID userId) {
        if (!isValidRoomId(roomId) || userId == null) {
            return Optional.empty();
        }
        return roomMemberRepository.findByRoomIdAndUserId(roomId, userId);
    }

    public RoomMember requireMembership(String roomId, UUID userId) {
        validateRoomId(roomId);
        return roomMemberRepository.findByRoomIdAndUserId(roomId, userId)
                .orElseThrow(() -> new AccessDeniedException("Not authorized to access this room"));
    }

    public RoomMember requireOwner(String roomId, UUID userId) {
        RoomMember member = requireMembership(roomId, userId);
        if (member.getRole() != RoomRole.OWNER) {
            throw new AccessDeniedException("Only the room owner can perform this action");
        }
        return member;
    }

    @Transactional
    public RoomWithRole createRoom(String name, UUID ownerId) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Room name is required");
        }
        String trimmedName = name.trim();
        if (trimmedName.length() > 200) {
            throw new IllegalArgumentException("Room name must be at most 200 characters");
        }

        String roomId = "room-" + UUID.randomUUID();
        Room room = new Room();
        room.setId(roomId);
        room.setName(trimmedName);
        room.setOwnerId(ownerId);
        room.setPrivate(true);
        Room savedRoom = roomRepository.save(room);

        RoomMember ownerMembership = new RoomMember();
        ownerMembership.setRoomId(savedRoom.getId());
        ownerMembership.setUserId(ownerId);
        ownerMembership.setRole(RoomRole.OWNER);
        roomMemberRepository.save(ownerMembership);

        roomStateRepository.createIfMissing(savedRoom.getId());

        return new RoomWithRole(savedRoom, RoomRole.OWNER);
    }

    public List<RoomWithRole> listRoomsForUser(UUID userId) {
        List<RoomMember> memberships = roomMemberRepository.findByUserId(userId);
        return memberships.stream()
                .map(m -> roomRepository.findById(m.getRoomId())
                        .map(room -> new RoomWithRole(room, m.getRole()))
                        .orElse(null))
                .filter(item -> item != null)
                .toList();
    }

    @Transactional
    public CreatedInvite createInvite(String roomId, UUID requesterId, int expiresInHours, Integer maxUses) {
        requireOwner(roomId, requesterId);

        if (expiresInHours < 1 || expiresInHours > 168) {
            throw new IllegalArgumentException("expiresInHours must be between 1 and 168");
        }
        int boundedMaxUses = (maxUses == null) ? 1 : maxUses;
        if (boundedMaxUses < 1 || boundedMaxUses > 1000) {
            throw new IllegalArgumentException("maxUses must be between 1 and 1000");
        }

        byte[] rawBytes = new byte[32];
        secureRandom.nextBytes(rawBytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(rawBytes);

        RoomInvite invite = new RoomInvite();
        invite.setRoomId(roomId);
        invite.setTokenHash(sha256Hex(rawToken));
        invite.setRole(RoomRole.EDITOR);
        invite.setCreatedBy(requesterId);
        invite.setExpiresAt(OffsetDateTime.now().plusHours(expiresInHours));
        invite.setMaxUses(boundedMaxUses);

        RoomInvite saved = roomInviteRepository.save(invite);
        return new CreatedInvite(saved.getId(), roomId, rawToken, saved.getExpiresAt(), saved.getMaxUses());
    }

    public List<InviteSummary> listInvites(String roomId, UUID requesterId) {
        requireOwner(roomId, requesterId);
        OffsetDateTime now = OffsetDateTime.now();
        return roomInviteRepository.findByRoomIdOrderByCreatedAtDesc(roomId).stream()
                .map(invite -> toInviteSummary(invite, now))
                .toList();
    }

    @Transactional
    public InviteSummary revokeInvite(String roomId, UUID inviteId, UUID requesterId) {
        requireOwner(roomId, requesterId);
        if (inviteId == null) {
            throw new IllegalArgumentException("Invitation ID is required");
        }

        RoomInvite invite = roomInviteRepository.findByIdAndRoomId(inviteId, roomId)
                .orElseThrow(() -> new IllegalArgumentException("Invitation not found"));

        if (!invite.isRevoked()) {
            invite.setRevoked(true);
            invite = roomInviteRepository.save(invite);
        }

        return toInviteSummary(invite, OffsetDateTime.now());
    }

    private static InviteSummary toInviteSummary(RoomInvite invite, OffsetDateTime now) {
        return new InviteSummary(
                invite.getId(),
                invite.getRoomId(),
                invite.getRole(),
                invite.getCreatedAt(),
                invite.getExpiresAt(),
                invite.getMaxUses(),
                invite.getUseCount(),
                computeInviteStatus(invite, now)
        );
    }

    private static InviteStatus computeInviteStatus(RoomInvite invite, OffsetDateTime now) {
        if (invite.isRevoked()) {
            return InviteStatus.REVOKED;
        }
        if (now.isAfter(invite.getExpiresAt())) {
            return InviteStatus.EXPIRED;
        }
        if (invite.getMaxUses() != null && invite.getUseCount() >= invite.getMaxUses()) {
            return InviteStatus.EXHAUSTED;
        }
        return InviteStatus.ACTIVE;
    }

    @Transactional
    public RoomWithRole acceptInvite(String roomId, String rawToken, UUID userId) {
        validateRoomId(roomId);
        if (rawToken == null || rawToken.isBlank()) {
            throw new IllegalArgumentException("Invite token is required");
        }

        String tokenHash = sha256Hex(rawToken.trim());
        RoomInvite invite = roomInviteRepository.findByTokenHashForUpdate(tokenHash)
                .orElseThrow(() -> new AccessDeniedException("Invalid invite token"));

        if (!invite.getRoomId().equals(roomId)) {
            throw new AccessDeniedException("Invite token does not belong to this room");
        }
        if (invite.isRevoked() || OffsetDateTime.now().isAfter(invite.getExpiresAt())) {
            throw new AccessDeniedException("Invite token has expired or been revoked");
        }
        if (invite.getMaxUses() != null && invite.getUseCount() >= invite.getMaxUses()) {
            throw new AccessDeniedException("Invite token has reached its maximum uses");
        }

        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("Room not found"));

        Optional<RoomMember> existingMember = roomMemberRepository.findByRoomIdAndUserId(roomId, userId);
        if (existingMember.isPresent()) {
            return new RoomWithRole(room, existingMember.get().getRole());
        }

        invite.setUseCount(invite.getUseCount() + 1);
        roomInviteRepository.save(invite);

        RoomMember member = new RoomMember();
        member.setRoomId(roomId);
        member.setUserId(userId);
        member.setRole(invite.getRole());
        roomMemberRepository.save(member);

        String username = userRepository.findById(userId)
                .map(User::getUsername)
                .orElse("Member");
        eventPublisher.publishEvent(new RoomMembershipChangedEvent(
                roomId, userId, username, member.getRole(), "MEMBER_ADDED"
        ));

        return new RoomWithRole(room, member.getRole());
    }

    @Transactional
    public MemberSummary addMemberByUsername(String roomId, UUID requesterId, String targetUsername, RoomRole role) {
        requireOwner(roomId, requesterId);
        if (targetUsername == null || targetUsername.isBlank()) {
            throw new IllegalArgumentException("Target username is required");
        }
        RoomRole assignedRole = (role == null || role == RoomRole.OWNER) ? RoomRole.EDITOR : role;
        Optional<User> targetUserOpt = userRepository.findByUsernameLower(targetUsername.trim().toLowerCase(Locale.ROOT));
        if (targetUserOpt.isEmpty() || !targetUserOpt.get().isEnabled()) {
            log.warn("[Room] Member add rejected in room {}: target account is missing or unavailable", roomId);
            throw new IllegalArgumentException("Unable to add member to this room");
        }
        User targetUser = targetUserOpt.get();

        Optional<RoomMember> existing = roomMemberRepository.findByRoomIdAndUserId(roomId, targetUser.getId());
        if (existing.isPresent()) {
            return new MemberSummary(targetUser.getId(), targetUser.getUsername(), existing.get().getRole());
        }

        RoomMember member = new RoomMember();
        member.setRoomId(roomId);
        member.setUserId(targetUser.getId());
        member.setRole(assignedRole);
        roomMemberRepository.save(member);

        eventPublisher.publishEvent(new RoomMembershipChangedEvent(
                roomId, targetUser.getId(), targetUser.getUsername(), assignedRole, "MEMBER_ADDED"
        ));

        return new MemberSummary(targetUser.getId(), targetUser.getUsername(), assignedRole);
    }

    public List<MemberSummary> listMembers(String roomId, UUID requesterId) {
        requireMembership(roomId, requesterId);
        return roomMemberRepository.findByRoomId(roomId).stream()
                .map(member -> {
                    String username = userRepository.findById(member.getUserId())
                            .map(User::getUsername)
                            .orElse("Member");
                    return new MemberSummary(member.getUserId(), username, member.getRole());
                })
                .toList();
    }

    @Transactional
    public MemberSummary updateMemberRole(String roomId, UUID requesterId, UUID targetUserId, RoomRole newRole) {
        requireOwner(roomId, requesterId);
        if (targetUserId == null) {
            throw new IllegalArgumentException("Target user ID is required");
        }
        if (newRole != RoomRole.EDITOR && newRole != RoomRole.VIEWER) {
            throw new IllegalArgumentException("Role must be EDITOR or VIEWER");
        }

        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("Room not found"));
        if (room.getOwnerId().equals(targetUserId) || requesterId.equals(targetUserId)) {
            throw new IllegalArgumentException("Room owner role cannot be changed");
        }

        RoomMember member = roomMemberRepository.findByRoomIdAndUserId(roomId, targetUserId)
                .orElseThrow(() -> new IllegalArgumentException("User is not a member of this room"));

        member.setRole(newRole);
        roomMemberRepository.save(member);

        if (!newRole.canEdit()) {
            List<String> sessionIds = wsSessionRegistry.getSessionIdsForUserInRoom(targetUserId, roomId);
            if (!sessionIds.isEmpty()) {
                eventPublisher.publishEvent(new RoomMemberRoleDowngradedEvent(roomId, targetUserId, sessionIds));
            }
        }

        String username = userRepository.findById(targetUserId)
                .map(User::getUsername)
                .orElse("Member");
        eventPublisher.publishEvent(new RoomMembershipChangedEvent(
                roomId, targetUserId, username, newRole, "ROLE_UPDATED"
        ));
        return new MemberSummary(targetUserId, username, newRole);
    }

    @Transactional
    public void removeMember(String roomId, UUID requesterId, UUID targetUserId) {
        validateRoomId(roomId);
        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("Room not found"));

        boolean isSelfLeave = requesterId.equals(targetUserId);
        if (!isSelfLeave) {
            requireOwner(roomId, requesterId);
        }
        if (room.getOwnerId().equals(targetUserId)) {
            throw new IllegalArgumentException("Room owner cannot be removed from the room");
        }

        if (!roomMemberRepository.existsByRoomIdAndUserId(roomId, targetUserId)) {
            throw new IllegalArgumentException("User is not a member of this room");
        }

        String username = userRepository.findById(targetUserId)
                .map(User::getUsername)
                .orElse("Member");
        roomMemberRepository.deleteByRoomIdAndUserId(roomId, targetUserId);
        eventPublisher.publishEvent(new RoomMembershipChangedEvent(
                roomId, targetUserId, username, RoomRole.VIEWER, "MEMBER_REMOVED"
        ));

        // Immediately evict active WebSocket room bindings and publish eviction for locks/presence cleanup.
        List<String> sessionIds = wsSessionRegistry.getSessionIdsForUserInRoom(targetUserId, roomId);
        wsSessionRegistry.revokeRoomAccess(targetUserId, roomId);
        if (!sessionIds.isEmpty()) {
            eventPublisher.publishEvent(new RoomMemberEvictedEvent(roomId, targetUserId, sessionIds));
        }
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public record RoomWithRole(Room room, RoomRole role) {
    }

    public record CreatedInvite(
            UUID inviteId,
            String roomId,
            String token,
            OffsetDateTime expiresAt,
            Integer maxUses) {
    }

    public record MemberSummary(UUID userId, String username, RoomRole role) {
    }

    public enum InviteStatus {
        ACTIVE,
        EXPIRED,
        EXHAUSTED,
        REVOKED
    }

    public record InviteSummary(
            UUID id,
            String roomId,
            RoomRole role,
            OffsetDateTime createdAt,
            OffsetDateTime expiresAt,
            Integer maxUses,
            int useCount,
            InviteStatus status) {
    }
}

