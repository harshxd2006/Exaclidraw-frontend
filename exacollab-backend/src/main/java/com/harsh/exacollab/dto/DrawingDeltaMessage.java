package com.harsh.exacollab.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Map;

public class DrawingDeltaMessage {

    @Size(max = 100, message = "Sender must be at most 100 characters")
    private String sender;

    @Size(max = 500, message = "Too many upserted elements in a single delta")
    private List<@NotNull(message = "Upserted element must not be null") Map<String, Object>> upsertedElements;

    @Size(max = 500, message = "Too many deleted elements in a single delta")
    private Map<
            @NotBlank(message = "Deleted element ID is required")
            @Pattern(regexp = "^[a-zA-Z0-9_-]{1,120}$", message = "Invalid deleted element ID format") String,
            @NotNull(message = "Deletion version is required")
            @Min(value = 1L, message = "Deletion version must be positive")
            @Max(value = 1_000_000_000L, message = "Deletion version exceeds limit") Long> deletedElementVersions;

    public DrawingDeltaMessage() {
    }

    public String getSender() {
        return sender;
    }

    public void setSender(String sender) {
        this.sender = sender;
    }

    public List<Map<String, Object>> getUpsertedElements() {
        return upsertedElements;
    }

    public void setUpsertedElements(List<Map<String, Object>> upsertedElements) {
        this.upsertedElements = upsertedElements;
    }

    public Map<String, Long> getDeletedElementVersions() {
        return deletedElementVersions;
    }

    public void setDeletedElementVersions(Map<String, Long> deletedElementVersions) {
        this.deletedElementVersions = deletedElementVersions;
    }
}
