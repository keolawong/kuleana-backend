package com.kuleanasystems.auth.repository;

import com.kuleanasystems.auth.entity.AccessGroup;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AccessGroupRepository extends JpaRepository<AccessGroup, UUID> {
    List<AccessGroup> findByOrgIdOrderByDisplayNameAsc(UUID orgId);
    List<AccessGroup> findByOrgIdAndIsActiveTrueOrderByDisplayNameAsc(UUID orgId);
    List<AccessGroup> findByOrgIdIsNullOrderByDisplayNameAsc();
    Optional<AccessGroup> findByOrgIdAndSlugIgnoreCase(UUID orgId, String slug);
    Optional<AccessGroup> findByOrgIdIsNullAndSlugIgnoreCase(String slug);
}
