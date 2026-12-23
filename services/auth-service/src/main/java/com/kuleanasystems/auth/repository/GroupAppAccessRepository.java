package com.kuleanasystems.auth.repository;

import com.kuleanasystems.auth.entity.GroupAppAccess;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GroupAppAccessRepository extends JpaRepository<GroupAppAccess, UUID> {
    List<GroupAppAccess> findByGroupIdInAndIsActiveTrue(Collection<UUID> groupIds);
    List<GroupAppAccess> findByOrgIdAndIsActiveTrue(UUID orgId);
    List<GroupAppAccess> findByGroupIdAndOrgId(UUID groupId, UUID orgId);
    List<GroupAppAccess> findByOrgIdAndSubAppIdAndIsActiveTrue(UUID orgId, UUID subAppId);
    Optional<GroupAppAccess> findByGroupIdAndOrgIdAndSubAppId(UUID groupId, UUID orgId, UUID subAppId);
    void deleteByGroupIdAndOrgId(UUID groupId, UUID orgId);
}
