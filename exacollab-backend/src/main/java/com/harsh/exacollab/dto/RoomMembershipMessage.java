package com.harsh.exacollab.dto;

import com.harsh.exacollab.entity.RoomRole;

import java.util.UUID;

/**
 * Broadcast payload sent to authorized room subscribers when a member's
 * role or membership changes in real time.
 */
public record RoomMembershipMessage(
        String roomId,
        UUID userId,
        String username,
        RoomRole role,
        String action
) {
}

