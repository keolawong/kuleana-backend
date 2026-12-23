package com.kuleanasystems.auth.repository;

import com.kuleanasystems.auth.entity.Organization;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrganizationRepository extends JpaRepository<Organization, UUID> {
    Optional<Organization> findBySlugIgnoreCase(String slug);
    Optional<Organization> findFirstByIsDefaultTrue();
    List<Organization> findByStatusOrderByNameAsc(String status);
    List<Organization> findAllByOrderByOrgNumberAsc();
    boolean existsBySlugIgnoreCase(String slug);
}
