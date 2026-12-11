package com.harsh.exacollab.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class AcceptInviteRequest {

    @NotBlank(message = "Room ID is required")
    @Size(max = 100)
    private String roomId;

    @NotBlank(message = "Invite token is required")
    @Size(max = 256)
    private String inviteToken;

    public String getRoomId() {
        return roomId;
    }

    public void setRoomId(String roomId) {
        this.roomId = roomId;
    }

    public String getInviteToken() {
        return inviteToken;
    }

    public void setInviteToken(String inviteToken) {
        this.inviteToken = inviteToken;
    }
}

