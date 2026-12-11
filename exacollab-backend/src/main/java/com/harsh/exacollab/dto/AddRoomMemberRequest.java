package com.harsh.exacollab.dto;

import com.harsh.exacollab.entity.RoomRole;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class AddRoomMemberRequest {

    @NotBlank(message = "Username is required")
    @Size(max = 50)
    private String username;

    private RoomRole role = RoomRole.EDITOR;

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public RoomRole getRole() {
        return role;
    }

    public void setRole(RoomRole role) {
        this.role = role;
    }
}

