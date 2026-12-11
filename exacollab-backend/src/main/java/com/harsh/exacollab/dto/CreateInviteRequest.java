package com.harsh.exacollab.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

public class CreateInviteRequest {

    @Min(value = 1, message = "expiresInHours must be at least 1")
    @Max(value = 168, message = "expiresInHours cannot exceed 168 hours")
    private int expiresInHours = 24;

    @Min(value = 1, message = "maxUses must be at least 1")
    @Max(value = 1000, message = "maxUses cannot exceed 1000")
    private Integer maxUses = 1;

    public int getExpiresInHours() {
        return expiresInHours;
    }

    public void setExpiresInHours(int expiresInHours) {
        this.expiresInHours = expiresInHours;
    }

    public Integer getMaxUses() {
        return maxUses;
    }

    public void setMaxUses(Integer maxUses) {
        this.maxUses = maxUses;
    }
}

