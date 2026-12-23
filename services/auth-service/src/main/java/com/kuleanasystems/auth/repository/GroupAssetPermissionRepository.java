package com.kuleanasystems.auth.repository;

import com.kuleanasystems.auth.entity.GroupAssetPermission;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface GroupAssetPermissionRepository extends JpaRepository<GroupAssetPermission, UUID> {
    List<GroupAssetPermission> findByGroupIdInAndOrgIdAndIsActiveTrue(Collection<UUID> groupIds, UUID orgId);
    List<GroupAssetPermission> findByGroupIdAndOrgIdAndSubAppIdAndIsActiveTrue(UUID groupId, UUID orgId, UUID subAppId);
    List<GroupAssetPermission> findByGroupIdAndOrgIdAndSubAppId(UUID groupId, UUID orgId, UUID subAppId);
    void deleteByGroupIdAndOrgIdAndSubAppId(UUID groupId, UUID orgId, UUID subAppId);
}
