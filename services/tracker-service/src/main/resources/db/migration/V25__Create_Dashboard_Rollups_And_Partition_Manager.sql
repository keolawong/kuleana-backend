-- V25__Create_Dashboard_Rollups_And_Partition_Manager.sql
-- Creates same-transaction audit_outbox, SSE stream_event log, pre-aggregated dashboard KPI &
-- hourly metrics rollups, enhances tracking_landing_zone for high-volume batch ingestion,
-- and installs the monthly partition maintenance function.

SET search_path TO tracker, public;

-- 1. Same-Transaction Audit Outbox (decouples hot write path from async chain sealing / downstream dispatch)
CREATE TABLE IF NOT EXISTS tracker.audit_outbox (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id          UUID NOT NULL,
    event_type      VARCHAR(80) NOT NULL,
    payload_jsonb   JSONB NOT NULL,
    status          VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    retry_count     INT NOT NULL DEFAULT 0,
    error_message   TEXT,
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),
    processed_at    TIMESTAMP WITH TIME ZONE,

    CONSTRAINT chk_audit_outbox_status CHECK (status IN ('PENDING', 'PROCESSED', 'DEAD_LETTER'))
);

CREATE INDEX IF NOT EXISTS idx_audit_outbox_pending
    ON tracker.audit_outbox (org_id, created_at ASC)
    WHERE status = 'PENDING';

-- 2. Live SSE Stream Event Log (supports Last-Event-ID resume without scanning process tables)
CREATE TABLE IF NOT EXISTS tracker.stream_event (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    org_id          UUID NOT NULL,
    event_type      VARCHAR(80) NOT NULL,
    process_id      UUID,
    root_process_id UUID,
    payload_jsonb   JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now())
);

CREATE INDEX IF NOT EXISTS idx_stream_event_org_id
    ON tracker.stream_event (org_id, id ASC);

CREATE INDEX IF NOT EXISTS idx_stream_event_created_brin
    ON tracker.stream_event USING BRIN (created_at);

-- 3. Pre-Aggregated KPI Snapshot (O(1) read for GET /api/v2/metrics/summary)
CREATE TABLE IF NOT EXISTS tracker.dashboard_kpi_snapshot (
    org_id                  UUID PRIMARY KEY,
    active_count            BIGINT NOT NULL DEFAULT 0,
    blocked_control_count   BIGINT NOT NULL DEFAULT 0,
    sla_at_risk_count       BIGINT NOT NULL DEFAULT 0,
    failed_24h_count        BIGINT NOT NULL DEFAULT 0,
    completed_1h_count      BIGINT NOT NULL DEFAULT 0,
    updated_at              TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now())
);

-- 4. Hourly Throughput & Duration Rollup (powers dashboard sparklines without raw partition scans)
CREATE TABLE IF NOT EXISTS tracker.dashboard_metrics_hourly (
    org_id              UUID NOT NULL,
    bucket_hour         TIMESTAMP WITH TIME ZONE NOT NULL,
    process_def_id      UUID NOT NULL,
    started_count       BIGINT NOT NULL DEFAULT 0,
    completed_count     BIGINT NOT NULL DEFAULT 0,
    failed_count        BIGINT NOT NULL DEFAULT 0,
    blocked_count       BIGINT NOT NULL DEFAULT 0,
    total_duration_ms   BIGINT NOT NULL DEFAULT 0,
    updated_at          TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    PRIMARY KEY (org_id, bucket_hour, process_def_id)
);

CREATE INDEX IF NOT EXISTS idx_dashboard_metrics_hourly_org_bucket
    ON tracker.dashboard_metrics_hourly (org_id, bucket_hour DESC);

-- 5. High-Volume Batch Ingestion Extensions on tracking_landing_zone
ALTER TABLE tracker.tracking_landing_zone
    ADD COLUMN IF NOT EXISTS org_id UUID,
    ADD COLUMN IF NOT EXISTS batch_id UUID,
    ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(255);

CREATE INDEX IF NOT EXISTS idx_tracking_landing_zone_active_claim
    ON tracker.tracking_landing_zone (status, created_at ASC)
    WHERE status IN ('LANDED', 'PROCESSING');

CREATE INDEX IF NOT EXISTS idx_tracking_landing_zone_batch_id
    ON tracker.tracking_landing_zone (batch_id)
    WHERE batch_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_tracking_landing_zone_org_idempotency
    ON tracker.tracking_landing_zone (org_id, idempotency_key)
    WHERE org_id IS NOT NULL AND idempotency_key IS NOT NULL;

-- 6. Partition Maintenance Function (invoked by ShedLock scheduled job)
CREATE OR REPLACE FUNCTION tracker.ensure_monthly_partitions(p_months_ahead INT DEFAULT 3)
RETURNS INT AS $$
DECLARE
    m_start         TIMESTAMPTZ;
    m_end           TIMESTAMPTZ;
    suffix          TEXT;
    i               INT;
    created_count   INT := 0;
    part_name       TEXT;
BEGIN
    IF p_months_ahead < 0 THEN
        RAISE EXCEPTION 'p_months_ahead must be >= 0';
    END IF;

    FOR i IN 0..p_months_ahead LOOP
        m_start := date_trunc('month', timezone('UTC', now())) + make_interval(months => i);
        m_end   := m_start + interval '1 month';
        suffix  := to_char(m_start, 'YYYY_MM');

        -- process_instance
        part_name := 'process_instance_' || suffix;
        IF to_regclass('tracker.' || part_name) IS NULL THEN
            EXECUTE format(
                'CREATE TABLE tracker.%I PARTITION OF tracker.process_instance FOR VALUES FROM (%L) TO (%L)',
                part_name, m_start, m_end
            );
            created_count := created_count + 1;
        END IF;

        -- process_hop
        part_name := 'process_hop_' || suffix;
        IF to_regclass('tracker.' || part_name) IS NULL THEN
            EXECUTE format(
                'CREATE TABLE tracker.%I PARTITION OF tracker.process_hop FOR VALUES FROM (%L) TO (%L)',
                part_name, m_start, m_end
            );
            created_count := created_count + 1;
        END IF;

        -- audit_event (enforce strict INSERT/SELECT only for runtime app; sealing reserved for tracker_audit_sealer)
        part_name := 'audit_event_' || suffix;
        IF to_regclass('tracker.' || part_name) IS NULL THEN
            EXECUTE format(
                'CREATE TABLE tracker.%I PARTITION OF tracker.audit_event FOR VALUES FROM (%L) TO (%L)',
                part_name, m_start, m_end
            );
            EXECUTE format('REVOKE UPDATE, DELETE, TRUNCATE ON tracker.%I FROM %I', part_name, '${db_app_user}');
            EXECUTE format('GRANT SELECT, INSERT ON tracker.%I TO %I', part_name, '${db_app_user}');
            IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tracker_audit_sealer') THEN
                EXECUTE format('GRANT SELECT ON tracker.%I TO tracker_audit_sealer', part_name);
                EXECUTE format('GRANT UPDATE (seq, prev_hash, hash, sealed_at) ON tracker.%I TO tracker_audit_sealer', part_name);
            END IF;
            created_count := created_count + 1;
        END IF;

        -- control_evaluation (enforce append-only grants on newly created partition)
        part_name := 'control_evaluation_' || suffix;
        IF to_regclass('tracker.' || part_name) IS NULL THEN
            EXECUTE format(
                'CREATE TABLE tracker.%I PARTITION OF tracker.control_evaluation FOR VALUES FROM (%L) TO (%L)',
                part_name, m_start, m_end
            );
            EXECUTE format('REVOKE UPDATE, DELETE, TRUNCATE ON tracker.%I FROM %I', part_name, '${db_app_user}');
            EXECUTE format('GRANT SELECT, INSERT ON tracker.%I TO %I', part_name, '${db_app_user}');
            created_count := created_count + 1;
        END IF;
    END LOOP;

    RETURN created_count;
END;
$$ LANGUAGE plpgsql;

SELECT tracker.ensure_monthly_partitions(6);

GRANT SELECT, INSERT, UPDATE, DELETE ON tracker.audit_outbox TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON tracker.stream_event TO ${db_app_user};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA tracker TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON tracker.dashboard_kpi_snapshot TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON tracker.dashboard_metrics_hourly TO ${db_app_user};
GRANT EXECUTE ON FUNCTION tracker.ensure_monthly_partitions(INT) TO ${db_app_user};
