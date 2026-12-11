package com.harsh.exacollab.repository;

import com.harsh.exacollab.entity.RoomMember;
import com.harsh.exacollab.entity.RoomMemberId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RoomMemberRepository extends JpaRepository<RoomMember, RoomMemberId> {

    boolean existsByRoomIdAndUserId(String roomId, UUID userId);

    Optional<RoomMember> findByRoomIdAndUserId(String roomId, UUID userId);

    List<RoomMember> findByUserId(UUID userId);

    List<RoomMember> findByRoomId(String roomId);

    void deleteByRoomIdAndUserId(String roomId, UUID userId);
}

