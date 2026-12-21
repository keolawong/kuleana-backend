package com.kahua.tracker.entity.v2;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "process_definition", schema = "tracker")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProcessDefinition {

    @Id
    private UUID id;

    @Column(name = "org_id")
    private UUID orgId; // NULL = global shared definition (SUPERADMIN-managed)

    @Column(name = "application_id")
    private UUID applicationId;

    @Column(nullable = false, length = 120)
    private String code;

    @Builder.Default
    @Column(nullable = false, length = 200)
    private String name = "";

    @Column(nullable = false)
    private Integer version;

    @Column(nullable = false, length = 30)
    private String status; // DRAFT | PUBLISHED | DEPRECATED

    @Column(name = "default_sla_seconds")
    private Integer defaultSlaSeconds;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "schema_jsonb", columnDefinition = "jsonb")
    private JsonNode schemaJsonb;

    @Column(name = "created_by", nullable = false, length = 160)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;
}
