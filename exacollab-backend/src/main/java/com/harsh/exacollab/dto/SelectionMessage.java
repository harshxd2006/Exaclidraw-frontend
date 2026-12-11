package com.harsh.exacollab.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

public class SelectionMessage {

    @Size(max = 100, message = "Sender must be at most 100 characters")
    private String sender;

    @Size(max = 120, message = "Session ID must be at most 120 characters")
    private String sessionId;

    @Size(max = 500, message = "Too many selected element IDs")
    private List<
            @NotBlank(message = "Selected element ID must not be blank")
            @Pattern(regexp = "^[a-zA-Z0-9_-]{1,120}$", message = "Invalid selected element ID format") String> selectedElementIds;

    @Size(max = 200, message = "Too many editing element IDs")
    private List<
            @NotBlank(message = "Editing element ID must not be blank")
            @Pattern(regexp = "^[a-zA-Z0-9_-]{1,120}$", message = "Invalid editing element ID format") String> editingElementIds;

    @Size(max = 120, message = "Client ID must be at most 120 characters")
    private String clientId;

    public SelectionMessage() {
    }

    public String getSender() {
        return sender;
    }

    public void setSender(String sender) {
        this.sender = sender;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public List<String> getSelectedElementIds() {
        return selectedElementIds;
    }

    public void setSelectedElementIds(List<String> selectedElementIds) {
        this.selectedElementIds = selectedElementIds;
    }

    public List<String> getEditingElementIds() {
        return editingElementIds;
    }

    public void setEditingElementIds(List<String> editingElementIds) {
        this.editingElementIds = editingElementIds;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }
}
