package com.harsh.exacollab.repository;

import com.harsh.exacollab.entity.Room;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RoomRepository extends JpaRepository<Room, String> {
}

