package com.kahua.registration.repository;

import com.kahua.registration.entity.RegistrationTrackingEvent;
import com.kahua.registration.entity.TrackingCategory;
import com.kahua.registration.entity.TrackingSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface RegistrationTrackingEventRepository extends JpaRepository<RegistrationTrackingEvent, UUID> {

    @Query("""
            SELECT e FROM RegistrationTrackingEvent e
            WHERE e.orgId = :orgId
              AND e.formId = :formId
              AND (:category IS NULL OR e.category = :category)
              AND (:eventType IS NULL OR e.eventType = :eventType)
              AND (:actorUserId IS NULL OR e.actorUserId = :actorUserId)
              AND (:entityType IS NULL OR e.entityType = :entityType)
              AND (:source IS NULL OR e.source = :source)
              AND (:fromTime IS NULL OR e.occurredAtUtc >= :fromTime)
              AND (:toTime IS NULL OR e.occurredAtUtc <= :toTime)
            ORDER BY e.occurredAtUtc DESC
            """)
    Page<RegistrationTrackingEvent> findFormActivity(
            @Param("orgId") UUID orgId,
            @Param("formId") UUID formId,
            @Param("category") TrackingCategory category,
            @Param("eventType") String eventType,
            @Param("actorUserId") String actorUserId,
            @Param("entityType") String entityType,
            @Param("source") TrackingSource source,
            @Param("fromTime") OffsetDateTime fromTime,
            @Param("toTime") OffsetDateTime toTime,
            Pageable pageable);

    @Query("""
            SELECT e FROM RegistrationTrackingEvent e
            WHERE e.orgId = :orgId
              AND e.formId = :formId
              AND e.eventType IN :eventTypes
              AND (:fromTime IS NULL OR e.occurredAtUtc >= :fromTime)
              AND (:toTime IS NULL OR e.occurredAtUtc <= :toTime)
            ORDER BY e.occurredAtUtc ASC
            """)
    List<RegistrationTrackingEvent> findFunnelEvents(
            @Param("orgId") UUID orgId,
            @Param("formId") UUID formId,
            @Param("eventTypes") Collection<String> eventTypes,
            @Param("fromTime") OffsetDateTime fromTime,
            @Param("toTime") OffsetDateTime toTime);

    List<RegistrationTrackingEvent> findByOrgIdAndSubmissionIdOrderByOccurredAtUtcDesc(UUID orgId, UUID submissionId);

    List<RegistrationTrackingEvent> findBySubmissionIdAndCategoryNotInOrderByOccurredAtUtcDesc(
            UUID submissionId, Collection<TrackingCategory> excludedCategories);
}
