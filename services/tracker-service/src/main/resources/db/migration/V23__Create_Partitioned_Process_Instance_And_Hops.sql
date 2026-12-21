-- V23__Create_Partitioned_Process_Instance_And_Hops.sql
-- Creates monthly range-partitioned process_instance (with parent-child hierarchy & ltree path)
-- and process_hop tables with high-volume composite, GiST, partial, and BRIN indexes.

SET search_path TO tracker, public;

-- 1. Process Instance (monthly range-partitioned on created_at)
CREATE TABLE IF NOT EXISTS tracker.process_instance (
    id                          UUID NOT NULL DEFAULT gen_random_uuid(),
    org_id                      UUID NOT NULL,
    process_def_id              UUID NOT NULL,
    definition_version          INT NOT NULL DEFAULT 1,
    process_type                VARCHAR(120) NOT NULL,
    external_id                 VARCHAR(255),
    source_service              VARCHAR(100),
    correlation_id              VARCHAR(128),
    idempotency_key             VARCHAR(255),
    root_process_id             UUID NOT NULL,
    parent_process_id           UUID,
    parent_process_created_at   TIMESTAMP WITH TIME ZONE,
    parent_hop_id               UUID,
    depth                       SMALLINT NOT NULL DEFAULT 0,
    path                        ltree NOT NULL,
    status                      VARCHAR(40) NOT NULL DEFAULT 'CREATED',
    control_state               VARCHAR(40) NOT NULL DEFAULT 'CLEAR',
    owner_id                    VARCHAR(150),
    current_step_key            VARCHAR(120),
    completed_steps             INT NOT NULL DEFAULT 0,
    total_steps                 INT NOT NULL DEFAULT 0,
    child_count                 INT NOT NULL DEFAULT 0,
    failed_child_count          INT NOT NULL DEFAULT 0,
    child_counts_jsonb          JSONB NOT NULL DEFAULT '{}'::jsonb,
    sla_due_at                  TIMESTAMP WITH TIME ZONE,
    started_at                  TIMESTAMP WITH TIME ZONE,
    completed_at                TIMESTAMP WITH TIME ZONE,
    metadata_jsonb              JSONB NOT NULL DEFAULT '{}'::jsonb,
    version                     BIGINT NOT NULL DEFAULT 0,
    created_by                  VARCHAR(150) NOT NULL,
    created_at                  TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),
    updated_by                  VARCHAR(150) NOT NULL,
    updated_at                  TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    PRIMARY KEY (id, created_at),
    CONSTRAINT fk_process_instance_def FOREIGN KEY (process_def_id)
        REFERENCES tracker.process_definition (id) ON DELETE RESTRICT,
    CONSTRAINT chk_process_instance_status CHECK (
        status IN ('CREATED', 'RUNNING', 'BLOCKED_ON_CONTROL', 'WAITING_ON_CHILDREN', 'COMPLETED', 'FAILED', 'CANCELLED')
    ),
    CONSTRAINT chk_process_instance_control_state CHECK (
        control_state IN ('CLEAR', 'PENDING_APPROVAL', 'BLOCKED', 'WAIVED', 'BREACHED')
    ),
    CONSTRAINT chk_process_instance_depth CHECK (depth >= 0)
) PARTITION BY RANGE (created_at);

-- Keyset pagination & dashboard indexes
CREATE INDEX IF NOT EXISTS idx_process_instance_org_created
    ON tracker.process_instance (org_id, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_process_instance_org_status_created
    ON tracker.process_instance (org_id, status, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_process_instance_org_type_created
    ON tracker.process_instance (org_id, process_type, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_process_instance_org_control_created
    ON tracker.process_instance (org_id, control_state, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_process_instance_org_owner_created
    ON tracker.process_instance (org_id, owner_id, created_at DESC, id DESC)
    WHERE owner_id IS NOT NULL;

-- Parent-child hierarchy & subtree indexes
CREATE INDEX IF NOT EXISTS idx_process_instance_org_root
    ON tracker.process_instance (org_id, root_process_id, depth, created_at);

CREATE INDEX IF NOT EXISTS idx_process_instance_org_parent
    ON tracker.process_instance (org_id, parent_process_id, created_at DESC, id DESC)
    WHERE parent_process_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_process_instance_path_gist
    ON tracker.process_instance USING GIST (path);

-- External ref, correlation & idempotency lookups
CREATE INDEX IF NOT EXISTS idx_process_instance_org_external
    ON tracker.process_instance (org_id, external_id, created_at DESC)
    WHERE external_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_process_instance_org_correlation
    ON tracker.process_instance (org_id, correlation_id)
    WHERE correlation_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_process_instance_org_idempotency
    ON tracker.process_instance (org_id, idempotency_key, created_at)
    WHERE idempotency_key IS NOT NULL;

-- Hot working-set partial indexes (keep active/SLA scans tiny in RAM)
CREATE INDEX IF NOT EXISTS idx_process_instance_active_hot
    ON tracker.process_instance (org_id, updated_at DESC, id DESC)
    WHERE status IN ('CREATED', 'RUNNING', 'BLOCKED_ON_CONTROL', 'WAITING_ON_CHILDREN');

CREATE INDEX IF NOT EXISTS idx_process_instance_sla_open
    ON tracker.process_instance (org_id, sla_due_at)
    WHERE sla_due_at IS NOT NULL AND completed_at IS NULL;

-- 2. Process Hop Execution (monthly range-partitioned on created_at)
CREATE TABLE IF NOT EXISTS tracker.process_hop (
    id                  UUID NOT NULL DEFAULT gen_random_uuid(),
    org_id              UUID NOT NULL,
    process_id          UUID NOT NULL,
    process_created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    root_process_id     UUID NOT NULL,
    step_def_id         UUID,
    step_key            VARCHAR(120) NOT NULL,
    hop_seq             INT NOT NULL,
    attempt_no          SMALLINT NOT NULL DEFAULT 1,
    status              VARCHAR(40) NOT NULL DEFAULT 'PENDING',
    actor_id            VARCHAR(150),
    actor_type          VARCHAR(30) NOT NULL DEFAULT 'SYSTEM',
    handoff_from        VARCHAR(150),
    handoff_to          VARCHAR(150),
    sla_due_at          TIMESTAMP WITH TIME ZONE,
    started_at          TIMESTAMP WITH TIME ZONE,
    completed_at        TIMESTAMP WITH TIME ZONE,
    duration_ms         BIGINT,
    retry_count         INT NOT NULL DEFAULT 0,
    payload_jsonb       JSONB NOT NULL DEFAULT '{}'::jsonb,
    error_jsonb         JSONB,
    created_by          VARCHAR(150) NOT NULL,
    created_at          TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),
    updated_at          TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    PRIMARY KEY (id, created_at),
    CONSTRAINT fk_process_hop_instance FOREIGN KEY (process_id, process_created_at)
        REFERENCES tracker.process_instance (id, created_at) ON DELETE RESTRICT,
    CONSTRAINT fk_process_hop_step_def FOREIGN KEY (step_def_id)
        REFERENCES tracker.process_step_definition (id) ON DELETE RESTRICT,
    CONSTRAINT chk_process_hop_status CHECK (
        status IN ('PENDING', 'IN_PROGRESS', 'AWAITING_APPROVAL', 'COMPLETED', 'FAILED', 'SKIPPED', 'WAIVED', 'COMPENSATED')
    ),
    CONSTRAINT chk_process_hop_actor_type CHECK (actor_type IN ('USER', 'SERVICE', 'SYSTEM')),
    CONSTRAINT chk_process_hop_attempt CHECK (attempt_no >= 1)
) PARTITION BY RANGE (created_at);

CREATE INDEX IF NOT EXISTS idx_process_hop_org_process_seq
    ON tracker.process_hop (org_id, process_id, hop_seq, created_at);

CREATE INDEX IF NOT EXISTS idx_process_hop_org_root
    ON tracker.process_hop (org_id, root_process_id, created_at);

CREATE INDEX IF NOT EXISTS idx_process_hop_sla_open
    ON tracker.process_hop (org_id, sla_due_at)
    WHERE sla_due_at IS NOT NULL AND completed_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_process_hop_created_brin
    ON tracker.process_hop USING BRIN (created_at);

-- Default safety-net partitions + initial monthly partitions (last month through +6 months)
CREATE TABLE IF NOT EXISTS tracker.process_instance_default
    PARTITION OF tracker.process_instance DEFAULT;

CREATE TABLE IF NOT EXISTS tracker.process_hop_default
    PARTITION OF tracker.process_hop DEFAULT;

DO $$
DECLARE
    m_start TIMESTAMPTZ;
    m_end   TIMESTAMPTZ;
    suffix  TEXT;
    i       INT;
BEGIN
    FOR i IN -1..6 LOOP
        m_start := date_trunc('month', timezone('UTC', now())) + make_interval(months => i);
        m_end   := m_start + interval '1 month';
        suffix  := to_char(m_start, 'YYYY_MM');

        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS tracker.process_instance_%s PARTITION OF tracker.process_instance FOR VALUES FROM (%L) TO (%L)',
            suffix, m_start, m_end
        );
        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS tracker.process_hop_%s PARTITION OF tracker.process_hop FOR VALUES FROM (%L) TO (%L)',
            suffix, m_start, m_end
        );
    END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE, DELETE ON tracker.process_instance TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON tracker.process_hop TO ${db_app_user};
