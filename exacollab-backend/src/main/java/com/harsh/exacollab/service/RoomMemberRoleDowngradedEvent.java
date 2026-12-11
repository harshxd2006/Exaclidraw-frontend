package com.harsh.exacollab.service;

import java.util.List;
import java.util.UUID;

public record RoomMemberRoleDowngradedEvent(String roomId, UUID userId, List<String> sessionIds) {
}

