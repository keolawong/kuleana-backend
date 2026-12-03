package com.kahua.tournament.repository;

import com.kahua.tournament.entity.Person;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PersonRepository extends JpaRepository<Person, UUID> {
    List<Person> findByOrgIdAndIsActiveTrueOrderByLastNameAscFirstNameAsc(UUID orgId);
    Page<Person> findByOrgIdAndIsActiveTrueOrderByLastNameAscFirstNameAsc(UUID orgId, Pageable pageable);
    List<Person> findByOrgIdOrderByLastNameAscFirstNameAsc(UUID orgId);
    Optional<Person> findByIdAndOrgId(UUID id, UUID orgId);
    Optional<Person> findBySourceSubmissionIdAndOrgId(UUID sourceSubmissionId, UUID orgId);
    List<Person> findByIdInAndOrgId(List<UUID> ids, UUID orgId);

    @Query("""
        SELECT p FROM Person p
        WHERE p.orgId = :orgId
          AND p.isActive = true
          AND (
            LOWER(CONCAT(p.firstName, ' ', p.lastName)) LIKE LOWER(CONCAT('%', :q, '%'))
            OR LOWER(COALESCE(p.email, '')) LIKE LOWER(CONCAT('%', :q, '%'))
            OR LOWER(COALESCE(p.membershipId, '')) LIKE LOWER(CONCAT('%', :q, '%'))
            OR CAST(p.id AS string) LIKE LOWER(CONCAT('%', :q, '%'))
          )
        ORDER BY p.lastName ASC, p.firstName ASC
        """)
    List<Person> searchActiveByOrgId(@Param("orgId") UUID orgId, @Param("q") String query);

    @Query("""
        SELECT p FROM Person p
        WHERE p.orgId = :orgId
          AND p.isActive = true
          AND (
            LOWER(CONCAT(p.firstName, ' ', p.lastName)) LIKE LOWER(CONCAT('%', :q, '%'))
            OR LOWER(COALESCE(p.email, '')) LIKE LOWER(CONCAT('%', :q, '%'))
            OR LOWER(COALESCE(p.membershipId, '')) LIKE LOWER(CONCAT('%', :q, '%'))
            OR CAST(p.id AS string) LIKE LOWER(CONCAT('%', :q, '%'))
          )
        ORDER BY p.lastName ASC, p.firstName ASC
        """)
    Page<Person> searchActiveByOrgId(@Param("orgId") UUID orgId, @Param("q") String query, Pageable pageable);
}
