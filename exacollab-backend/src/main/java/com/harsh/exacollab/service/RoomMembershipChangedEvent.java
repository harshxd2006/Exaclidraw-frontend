package com.harsh.exacollab.service;

import com.harsh.exacollab.entity.RoomRole;

import java.util.UUID;

/**
 * Published inside room membership transactions when a member is added,
 * removed, or changes role so subscribers can synchronize UI/permissions after commit.
 */
public record RoomMembershipChangedEvent(
        String roomId,
        UUID targetUserId,
        String targetUsername,
        RoomRole role,
        String action
) {
}

