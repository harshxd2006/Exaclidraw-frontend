package com.harsh.exacollab.repository;

import com.harsh.exacollab.entity.RoomInvite;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RoomInviteRepository extends JpaRepository<RoomInvite, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM RoomInvite i WHERE i.tokenHash = :tokenHash")
    Optional<RoomInvite> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

    List<RoomInvite> findByRoomIdOrderByCreatedAtDesc(String roomId);

    Optional<RoomInvite> findByIdAndRoomId(UUID id, String roomId);
}
