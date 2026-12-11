package com.harsh.exacollab.repository;

import com.harsh.exacollab.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByUsernameLower(String usernameLower);

    boolean existsByUsernameLower(String usernameLower);
}

