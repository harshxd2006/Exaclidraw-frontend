package com.harsh.exacollab.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.HashMap;

@Entity
@Table(name = "room_states")
public class RoomState {

    @Id
    @Column(name = "room_id", length = 100)
    private String roomId;

    @Column(nullable = false, length = 100)
    private String sender;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private List<Map<String, Object>> elements;

    @Column(name = "updated_at", columnDefinition = "timestamptz")
    private OffsetDateTime updatedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "deleted_element_versions", columnDefinition = "jsonb", nullable = false)
    private Map<String, Long> deletedElementVersions = new HashMap<>();

    @Column(name = "evicted_tombstone_bloom", columnDefinition = "text")
    private String evictedTombstoneBloom;

    public RoomState() {
    }

    public String getRoomId() {
        return roomId;
    }

    public void setRoomId(String roomId) {
        this.roomId = roomId;
    }

    public String getSender() {
        return sender;
    }

    public void setSender(String sender) {
        this.sender = sender;
    }

    public List<Map<String, Object>> getElements() {
        return elements;
    }

    public void setElements(List<Map<String, Object>> elements) {
        this.elements = elements;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(OffsetDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public Map<String, Long> getDeletedElementVersions() {
    return deletedElementVersions;
}

    public void setDeletedElementVersions(Map<String, Long> deletedElementVersions) {
        this.deletedElementVersions = deletedElementVersions;
    }

    public String getEvictedTombstoneBloom() {
        return evictedTombstoneBloom;
    }

    public void setEvictedTombstoneBloom(String evictedTombstoneBloom) {
        this.evictedTombstoneBloom = evictedTombstoneBloom;
    }
}