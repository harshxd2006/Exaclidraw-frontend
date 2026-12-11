package com.harsh.exacollab.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public class ElementLockMessage {

    @NotBlank(message = "Element ID is required")
    @Pattern(regexp = "^[a-zA-Z0-9_-]{1,120}$", message = "Invalid element ID format")
    private String elementId;

    @Size(max = 100, message = "Username must be at most 100 characters")
    private String username;

    @Size(max = 120, message = "Client ID must be at most 120 characters")
    private String clientId;

    public ElementLockMessage() {
    }

    public String getElementId() {
        return elementId;
    }

    public void setElementId(String elementId) {
        this.elementId = elementId;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }
}
