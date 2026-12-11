package com.harsh.exacollab.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class CollaborationMessage {

    @Size(max = 100, message = "Sender must be at most 100 characters")
    private String sender;

    @NotBlank(message = "Message content is required")
    @Size(max = 2000, message = "Message content must be at most 2000 characters")
    private String content;

    public CollaborationMessage() {
    }

    public String getSender() {
        return sender;
    }

    public void setSender(String sender) {
        this.sender = sender;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }
}
