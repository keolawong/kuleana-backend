package com.kuleanasystems.auth.repository;

import com.kuleanasystems.auth.entity.PlatformAdmin;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface PlatformAdminRepository extends JpaRepository<PlatformAdmin, UUID> {
    List<PlatformAdmin> findByUserId(UUID userId);
    List<PlatformAdmin> findByGroupIdIn(Collection<UUID> groupIds);
    boolean existsByUserIdAndRole(UUID userId, String role);
    boolean existsByGroupIdAndRole(UUID groupId, String role);
}
