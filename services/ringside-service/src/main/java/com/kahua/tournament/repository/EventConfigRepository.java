package com.kahua.tournament.repository;

import com.kahua.tournament.entity.EventConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EventConfigRepository extends JpaRepository<EventConfig, UUID> {
    List<EventConfig> findByOrgIdOrderByNameAsc(UUID orgId);
    Optional<EventConfig> findByIdAndOrgId(UUID id, UUID orgId);
}
