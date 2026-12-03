package com.kahua.tournament.repository;

import com.kahua.tournament.entity.Person;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PersonRepository extends JpaRepository<Person, UUID> {
    interface EnrichedPersonProjection {
        UUID getId();
        UUID getOrgId();
        UUID getSourceSubmissionId();
        UUID getSchoolId();
        String getSchoolName();
        UUID getRankId();
        String getRankName();
        UUID getGenderItemId();
        String getGenderName();
        String getFirstName();
        String getLastName();
        String getEmail();
        LocalDate getDateOfBirth();
        Double getWeight();
        Double getHeight();
        String getMembershipId();
        boolean getIsActive();
        Instant getInfoChangedAckAtUtc();
        Instant getCreatedAtUtc();
        Instant getUpdatedAtUtc();
    }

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

    @Query(
        value = """
            SELECT p.id AS id,
                   p.orgId AS orgId,
                   p.sourceSubmissionId AS sourceSubmissionId,
                   p.schoolId AS schoolId,
                   COALESCE(NULLIF(s.displayName, ''), s.name) AS schoolName,
                   p.rankId AS rankId,
                   r.displayText AS rankName,
                   p.genderItemId AS genderItemId,
                   g.displayText AS genderName,
                   p.firstName AS firstName,
                   p.lastName AS lastName,
                   p.email AS email,
                   p.dateOfBirth AS dateOfBirth,
                   p.weight AS weight,
                   p.height AS height,
                   p.membershipId AS membershipId,
                   p.isActive AS isActive,
                   p.infoChangedAckAtUtc AS infoChangedAckAtUtc,
                   p.createdAtUtc AS createdAtUtc,
                   p.updatedAtUtc AS updatedAtUtc
            FROM Person p
            LEFT JOIN School s ON p.schoolId = s.id AND s.orgId = p.orgId
            LEFT JOIN Rank r ON p.rankId = r.id AND r.orgId = p.orgId
            LEFT JOIN TournamentCollectionItem g ON p.genderItemId = g.id AND g.orgId = p.orgId
            WHERE p.orgId = :orgId
              AND p.isActive = true
              AND (
                :q = ''
                OR LOWER(CONCAT(p.firstName, ' ', p.lastName)) LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(COALESCE(p.email, '')) LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(COALESCE(p.membershipId, '')) LIKE LOWER(CONCAT('%', :q, '%'))
                OR CAST(p.id AS string) LIKE LOWER(CONCAT('%', :q, '%'))
              )
            ORDER BY p.lastName ASC, p.firstName ASC
            """,
        countQuery = """
            SELECT COUNT(p.id)
            FROM Person p
            WHERE p.orgId = :orgId
              AND p.isActive = true
              AND (
                :q = ''
                OR LOWER(CONCAT(p.firstName, ' ', p.lastName)) LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(COALESCE(p.email, '')) LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(COALESCE(p.membershipId, '')) LIKE LOWER(CONCAT('%', :q, '%'))
                OR CAST(p.id AS string) LIKE LOWER(CONCAT('%', :q, '%'))
              )
            """
    )
    Page<EnrichedPersonProjection> findEnrichedActivePage(
        @Param("orgId") UUID orgId,
        @Param("q") String query,
        Pageable pageable
    );

    @Query("""
        SELECT p.id AS id,
               p.orgId AS orgId,
               p.sourceSubmissionId AS sourceSubmissionId,
               p.schoolId AS schoolId,
               COALESCE(NULLIF(s.displayName, ''), s.name) AS schoolName,
               p.rankId AS rankId,
               r.displayText AS rankName,
               p.genderItemId AS genderItemId,
               g.displayText AS genderName,
               p.firstName AS firstName,
               p.lastName AS lastName,
               p.email AS email,
               p.dateOfBirth AS dateOfBirth,
               p.weight AS weight,
               p.height AS height,
               p.membershipId AS membershipId,
               p.isActive AS isActive,
               p.infoChangedAckAtUtc AS infoChangedAckAtUtc,
               p.createdAtUtc AS createdAtUtc,
               p.updatedAtUtc AS updatedAtUtc
        FROM Person p
        LEFT JOIN School s ON p.schoolId = s.id AND s.orgId = p.orgId
        LEFT JOIN Rank r ON p.rankId = r.id AND r.orgId = p.orgId
        LEFT JOIN TournamentCollectionItem g ON p.genderItemId = g.id AND g.orgId = p.orgId
        WHERE p.orgId = :orgId
          AND p.isActive = true
          AND (
            :q = ''
            OR LOWER(CONCAT(p.firstName, ' ', p.lastName)) LIKE LOWER(CONCAT('%', :q, '%'))
            OR LOWER(COALESCE(p.email, '')) LIKE LOWER(CONCAT('%', :q, '%'))
            OR LOWER(COALESCE(p.membershipId, '')) LIKE LOWER(CONCAT('%', :q, '%'))
            OR CAST(p.id AS string) LIKE LOWER(CONCAT('%', :q, '%'))
          )
        ORDER BY p.lastName ASC, p.firstName ASC
        """)
    List<EnrichedPersonProjection> findEnrichedActiveList(
        @Param("orgId") UUID orgId,
        @Param("q") String query
    );

    @Query("""
        SELECT p.id AS id,
               p.orgId AS orgId,
               p.sourceSubmissionId AS sourceSubmissionId,
               p.schoolId AS schoolId,
               COALESCE(NULLIF(s.displayName, ''), s.name) AS schoolName,
               p.rankId AS rankId,
               r.displayText AS rankName,
               p.genderItemId AS genderItemId,
               g.displayText AS genderName,
               p.firstName AS firstName,
               p.lastName AS lastName,
               p.email AS email,
               p.dateOfBirth AS dateOfBirth,
               p.weight AS weight,
               p.height AS height,
               p.membershipId AS membershipId,
               p.isActive AS isActive,
               p.infoChangedAckAtUtc AS infoChangedAckAtUtc,
               p.createdAtUtc AS createdAtUtc,
               p.updatedAtUtc AS updatedAtUtc
        FROM Person p
        LEFT JOIN School s ON p.schoolId = s.id AND s.orgId = p.orgId
        LEFT JOIN Rank r ON p.rankId = r.id AND r.orgId = p.orgId
        LEFT JOIN TournamentCollectionItem g ON p.genderItemId = g.id AND g.orgId = p.orgId
        WHERE p.id = :personId
          AND p.orgId = :orgId
        """)
    Optional<EnrichedPersonProjection> findEnrichedByIdAndOrgId(
        @Param("personId") UUID personId,
        @Param("orgId") UUID orgId
    );
}
