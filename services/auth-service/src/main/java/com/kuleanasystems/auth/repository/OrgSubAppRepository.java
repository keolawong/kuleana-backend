package com.kuleanasystems.auth.repository;

import com.kuleanasystems.auth.entity.OrgSubApp;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrgSubAppRepository extends JpaRepository<OrgSubApp, UUID> {
    List<OrgSubApp> findByOrgId(UUID orgId);
    List<OrgSubApp> findByOrgIdAndIsEnabledTrue(UUID orgId);
    Optional<OrgSubApp> findByOrgIdAndSubAppId(UUID orgId, UUID subAppId);
}
