package com.harsh.exacollab.repository;

import com.harsh.exacollab.entity.RevokedToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

public interface RevokedTokenRepository extends JpaRepository<RevokedToken, String> {

    boolean existsByJtiAndExpiresAtAfter(String jti, Instant now);

    @Modifying
    @Transactional
    int deleteByExpiresAtBefore(Instant cutoff);
}

