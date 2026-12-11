package com.harsh.exacollab.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public class CursorMessage {

    @Size(max = 100, message = "Sender must be at most 100 characters")
    private String sender;

    @Size(max = 120, message = "Cursor ID must be at most 120 characters")
    private String cursorId;

    @Size(max = 120, message = "Session ID must be at most 120 characters")
    private String sessionId;

    @NotNull(message = "Cursor x coordinate is required")
    @DecimalMin(value = "-10000000.0", message = "Cursor x coordinate out of bounds")
    @DecimalMax(value = "10000000.0", message = "Cursor x coordinate out of bounds")
    private Double x;

    @NotNull(message = "Cursor y coordinate is required")
    @DecimalMin(value = "-10000000.0", message = "Cursor y coordinate out of bounds")
    @DecimalMax(value = "10000000.0", message = "Cursor y coordinate out of bounds")
    private Double y;

    public CursorMessage() {
    }

    public String getSender() {
        return sender;
    }

    public void setSender(String sender) {
        this.sender = sender;
    }

    public String getCursorId() {
        return cursorId;
    }

    public void setCursorId(String cursorId) {
        this.cursorId = cursorId;
    }

    public Double getX() {
        return x;
    }

    public void setX(Double x) {
        this.x = x;
    }

    public Double getY() {
        return y;
    }

    public void setY(Double y) {
        this.y = y;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }
}
