package com.harsh.exacollab.dto;

import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public class DrawingRequest {

    @NotBlank(message = "Drawing title is required")
    @Size(max = 200, message = "Drawing title must be at most 200 characters")
    private String title;

    @NotNull(message = "Drawing data is required")
    @Size(max = 32, message = "Drawing sceneData cannot exceed 32 top-level keys")
    private Map<String, Object> sceneData;

    public DrawingRequest() {
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public Map<String, Object> getSceneData() {
        return sceneData;
    }

    public void setSceneData(Map<String, Object> sceneData) {
        this.sceneData = sceneData;
    }
}
