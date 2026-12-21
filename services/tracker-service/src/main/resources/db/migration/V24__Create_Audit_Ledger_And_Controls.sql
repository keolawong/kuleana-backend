-- V24__Create_Audit_Ledger_And_Controls.sql
-- Creates tamper-evident append-only audit_event & audit_checkpoint tables with DB-level
-- immutability triggers, plus preventative/detective control definitions, evaluations,
-- four-eyes approval requests/decisions (with SoD trigger), and control findings.

SET search_path TO tracker, public;

-- 1. Append-Only Audit Ledger (monthly range-partitioned on occurred_at)
CREATE TABLE IF NOT EXISTS tracker.audit_event (
    id                  UUID NOT NULL DEFAULT gen_random_uuid(),
    org_id              UUID NOT NULL,
    seq                 BIGINT,
    occurred_at         TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),
    actor_id            VARCHAR(150) NOT NULL,
    actor_type          VARCHAR(30) NOT NULL DEFAULT 'USER',
    actor_roles         TEXT[] NOT NULL DEFAULT ARRAY[]::TEXT[],
    action              VARCHAR(100) NOT NULL,
    entity_type         VARCHAR(80) NOT NULL,
    entity_id           UUID,
    process_id          UUID,
    root_process_id     UUID,
    parent_process_id   UUID,
    hop_id              UUID,
    correlation_id      VARCHAR(128),
    request_id          VARCHAR(128),
    source_ip_hash      VARCHAR(128),
    user_agent_hash     VARCHAR(128),
    reason_code         VARCHAR(80),
    control_id          UUID,
    outcome             VARCHAR(30) NOT NULL DEFAULT 'ALLOWED',
    before_jsonb        JSONB,
    after_jsonb         JSONB,
    prev_hash           BYTEA,
    hash                BYTEA,
    sealed_at           TIMESTAMP WITH TIME ZONE,

    PRIMARY KEY (id, occurred_at),
    CONSTRAINT chk_audit_event_actor_type CHECK (actor_type IN ('USER', 'SERVICE', 'SYSTEM')),
    CONSTRAINT chk_audit_event_outcome CHECK (outcome IN ('ALLOWED', 'DENIED', 'BREACH', 'WAIVED'))
) PARTITION BY RANGE (occurred_at);

CREATE INDEX IF NOT EXISTS idx_audit_event_org_seq
    ON tracker.audit_event (org_id, seq)
    WHERE seq IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_audit_event_org_unsealed
    ON tracker.audit_event (org_id, occurred_at ASC, id ASC)
    WHERE hash IS NULL;

CREATE INDEX IF NOT EXISTS idx_audit_event_org_process_occurred
    ON tracker.audit_event (org_id, process_id, occurred_at DESC, id DESC)
    WHERE process_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_audit_event_org_root_occurred
    ON tracker.audit_event (org_id, root_process_id, occurred_at DESC, id DESC)
    WHERE root_process_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_audit_event_org_occurred
    ON tracker.audit_event (org_id, occurred_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_audit_event_occurred_brin
    ON tracker.audit_event USING BRIN (occurred_at);

-- Immutability trigger: blocks INSERT with pre-populated seal columns (unless tracker_audit_sealer),
-- blocks DELETE/TRUNCATE always, and allows UPDATE only by tracker_audit_sealer on unsealed rows.
CREATE OR REPLACE FUNCTION tracker.enforce_audit_event_immutability()
RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF (NEW.seq IS NOT NULL OR NEW.prev_hash IS NOT NULL OR NEW.hash IS NOT NULL OR NEW.sealed_at IS NOT NULL)
           AND current_user <> 'tracker_audit_sealer' THEN
            RAISE EXCEPTION 'tracker.audit_event inserts must leave seal columns (seq, prev_hash, hash, sealed_at) NULL';
        END IF;
        RETURN NEW;
    END IF;

    IF TG_OP = 'DELETE' OR TG_OP = 'TRUNCATE' THEN
        RAISE EXCEPTION 'tracker.audit_event is strictly append-only; % is forbidden', TG_OP;
    END IF;

    IF TG_OP = 'UPDATE' THEN
        IF OLD.hash IS NOT NULL THEN
            RAISE EXCEPTION 'tracker.audit_event row % is sealed and immutable', OLD.id;
        END IF;

        IF NEW.id IS DISTINCT FROM OLD.id
           OR NEW.org_id IS DISTINCT FROM OLD.org_id
           OR NEW.occurred_at IS DISTINCT FROM OLD.occurred_at
           OR NEW.actor_id IS DISTINCT FROM OLD.actor_id
           OR NEW.actor_type IS DISTINCT FROM OLD.actor_type
           OR NEW.actor_roles IS DISTINCT FROM OLD.actor_roles
           OR NEW.action IS DISTINCT FROM OLD.action
           OR NEW.entity_type IS DISTINCT FROM OLD.entity_type
           OR NEW.entity_id IS DISTINCT FROM OLD.entity_id
           OR NEW.process_id IS DISTINCT FROM OLD.process_id
           OR NEW.root_process_id IS DISTINCT FROM OLD.root_process_id
           OR NEW.parent_process_id IS DISTINCT FROM OLD.parent_process_id
           OR NEW.hop_id IS DISTINCT FROM OLD.hop_id
           OR NEW.correlation_id IS DISTINCT FROM OLD.correlation_id
           OR NEW.request_id IS DISTINCT FROM OLD.request_id
           OR NEW.source_ip_hash IS DISTINCT FROM OLD.source_ip_hash
           OR NEW.user_agent_hash IS DISTINCT FROM OLD.user_agent_hash
           OR NEW.reason_code IS DISTINCT FROM OLD.reason_code
           OR NEW.control_id IS DISTINCT FROM OLD.control_id
           OR NEW.outcome IS DISTINCT FROM OLD.outcome
           OR NEW.before_jsonb IS DISTINCT FROM OLD.before_jsonb
           OR NEW.after_jsonb IS DISTINCT FROM OLD.after_jsonb THEN
            RAISE EXCEPTION 'tracker.audit_event update may only populate seal columns (seq, prev_hash, hash, sealed_at)';
        END IF;

        IF NEW.hash IS NULL OR NEW.seq IS NULL THEN
            RAISE EXCEPTION 'tracker.audit_event sealing requires non-null seq and hash';
        END IF;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_event_immutable_row
    BEFORE INSERT OR UPDATE OR DELETE ON tracker.audit_event
    FOR EACH ROW EXECUTE FUNCTION tracker.enforce_audit_event_immutability();

CREATE TRIGGER trg_audit_event_immutable_truncate
    BEFORE TRUNCATE ON tracker.audit_event
    FOR EACH STATEMENT EXECUTE FUNCTION tracker.enforce_audit_event_immutability();

-- 2. Signed Merkle Checkpoints (append-only)
CREATE TABLE IF NOT EXISTS tracker.audit_checkpoint (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id          UUID NOT NULL,
    from_seq        BIGINT NOT NULL,
    to_seq          BIGINT NOT NULL,
    event_count     INT NOT NULL,
    merkle_root     BYTEA NOT NULL,
    signature       BYTEA NOT NULL,
    signing_key_id  VARCHAR(120),
    gcs_uri         TEXT,
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    CONSTRAINT uq_audit_checkpoint_org_range UNIQUE (org_id, from_seq, to_seq),
    CONSTRAINT chk_audit_checkpoint_seq CHECK (to_seq >= from_seq AND event_count >= 1)
);

CREATE INDEX IF NOT EXISTS idx_audit_checkpoint_org_created
    ON tracker.audit_checkpoint (org_id, created_at DESC);

CREATE OR REPLACE FUNCTION tracker.enforce_strict_append_only()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'Table %.% is strictly append-only; % is forbidden', TG_TABLE_SCHEMA, TG_TABLE_NAME, TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_checkpoint_immutable_row
    BEFORE UPDATE OR DELETE ON tracker.audit_checkpoint
    FOR EACH ROW EXECUTE FUNCTION tracker.enforce_strict_append_only();

CREATE TRIGGER trg_audit_checkpoint_immutable_truncate
    BEFORE TRUNCATE ON tracker.audit_checkpoint
    FOR EACH STATEMENT EXECUTE FUNCTION tracker.enforce_strict_append_only();

-- 3. Versioned Control Definitions (Preventative & Detective)
CREATE TABLE IF NOT EXISTS tracker.control_definition (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id              UUID NOT NULL,
    code                VARCHAR(120) NOT NULL,
    name                VARCHAR(255) NOT NULL,
    description         TEXT,
    version             INT NOT NULL DEFAULT 1,
    control_type        VARCHAR(30) NOT NULL,
    process_def_id      UUID REFERENCES tracker.process_definition (id) ON DELETE RESTRICT,
    step_key            VARCHAR(120),
    trigger_point       VARCHAR(30) NOT NULL,
    rule_jsonb          JSONB NOT NULL DEFAULT '{}'::jsonb,
    severity            VARCHAR(20) NOT NULL DEFAULT 'MEDIUM',
    fail_action         VARCHAR(30) NOT NULL DEFAULT 'BLOCK',
    owner_id            VARCHAR(150),
    is_active           BOOLEAN NOT NULL DEFAULT true,
    created_by          VARCHAR(150) NOT NULL,
    created_at          TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),
    updated_by          VARCHAR(150) NOT NULL,
    updated_at          TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    CONSTRAINT uq_control_definition_org_code_version UNIQUE (org_id, code, version),
    CONSTRAINT chk_control_def_type CHECK (control_type IN ('PREVENTATIVE', 'DETECTIVE')),
    CONSTRAINT chk_control_def_trigger CHECK (trigger_point IN ('PRE_TRANSITION', 'POST_TRANSITION', 'SCHEDULED')),
    CONSTRAINT chk_control_def_severity CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    CONSTRAINT chk_control_def_fail_action CHECK (fail_action IN ('BLOCK', 'ROUTE_TO_APPROVAL', 'ALERT', 'OPEN_EXCEPTION'))
);

CREATE INDEX IF NOT EXISTS idx_control_definition_org_scope
    ON tracker.control_definition (org_id, process_def_id, step_key, trigger_point)
    WHERE is_active = true;

-- Prevent mutating rule semantics once any control_evaluation references this definition version; forbid DELETE
CREATE OR REPLACE FUNCTION tracker.enforce_control_definition_immutability()
RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'DELETE' OR TG_OP = 'TRUNCATE' THEN
        RAISE EXCEPTION 'tracker.control_definition cannot be deleted; deactivate via is_active = false';
    END IF;

    IF TG_OP = 'UPDATE' THEN
        IF (NEW.code IS DISTINCT FROM OLD.code
            OR NEW.version IS DISTINCT FROM OLD.version
            OR NEW.control_type IS DISTINCT FROM OLD.control_type
            OR NEW.process_def_id IS DISTINCT FROM OLD.process_def_id
            OR NEW.step_key IS DISTINCT FROM OLD.step_key
            OR NEW.trigger_point IS DISTINCT FROM OLD.trigger_point
            OR NEW.rule_jsonb IS DISTINCT FROM OLD.rule_jsonb
            OR NEW.severity IS DISTINCT FROM OLD.severity
            OR NEW.fail_action IS DISTINCT FROM OLD.fail_action)
           AND EXISTS (SELECT 1 FROM tracker.control_evaluation ce WHERE ce.control_def_id = OLD.id) THEN
            RAISE EXCEPTION 'tracker.control_definition % is referenced by evaluations; create a new version instead', OLD.id;
        END IF;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_control_definition_immutable_row
    BEFORE UPDATE OR DELETE ON tracker.control_definition
    FOR EACH ROW EXECUTE FUNCTION tracker.enforce_control_definition_immutability();

CREATE TRIGGER trg_control_definition_immutable_truncate
    BEFORE TRUNCATE ON tracker.control_definition
    FOR EACH STATEMENT EXECUTE FUNCTION tracker.enforce_control_definition_immutability();

-- 4. Control Evaluations (monthly range-partitioned, append-only evidence of control execution)
CREATE TABLE IF NOT EXISTS tracker.control_evaluation (
    id                  UUID NOT NULL DEFAULT gen_random_uuid(),
    org_id              UUID NOT NULL,
    control_def_id      UUID NOT NULL REFERENCES tracker.control_definition (id) ON DELETE RESTRICT,
    control_version     INT NOT NULL,
    process_id          UUID NOT NULL,
    hop_id              UUID,
    outcome             VARCHAR(30) NOT NULL,
    evidence_jsonb      JSONB NOT NULL DEFAULT '{}'::jsonb,
    evaluated_by        VARCHAR(150) NOT NULL DEFAULT 'system',
    evaluated_at        TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    PRIMARY KEY (id, evaluated_at),
    CONSTRAINT chk_control_eval_outcome CHECK (outcome IN ('PASS', 'FAIL', 'SKIP', 'WAIVED'))
) PARTITION BY RANGE (evaluated_at);

CREATE INDEX IF NOT EXISTS idx_control_eval_org_process
    ON tracker.control_evaluation (org_id, process_id, evaluated_at DESC);

CREATE INDEX IF NOT EXISTS idx_control_eval_evaluated_brin
    ON tracker.control_evaluation USING BRIN (evaluated_at);

CREATE TRIGGER trg_control_evaluation_immutable_row
    BEFORE UPDATE OR DELETE ON tracker.control_evaluation
    FOR EACH ROW EXECUTE FUNCTION tracker.enforce_strict_append_only();

CREATE TRIGGER trg_control_evaluation_immutable_truncate
    BEFORE TRUNCATE ON tracker.control_evaluation
    FOR EACH STATEMENT EXECUTE FUNCTION tracker.enforce_strict_append_only();

-- 5. Four-Eyes Approval Requests & Decisions (with DB-enforced Segregation of Duties)
CREATE TABLE IF NOT EXISTS tracker.approval_request (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id                  UUID NOT NULL,
    process_id              UUID NOT NULL,
    process_created_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    hop_id                  UUID,
    control_eval_id         UUID,
    request_type            VARCHAR(30) NOT NULL DEFAULT 'CONTROL_GATE',
    requested_by            VARCHAR(150) NOT NULL,
    required_approvals      SMALLINT NOT NULL DEFAULT 1,
    approvals_received      SMALLINT NOT NULL DEFAULT 0,
    payload_hash            BYTEA NOT NULL,
    status                  VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    reason_code             VARCHAR(80),
    reason_text             TEXT,
    ticket_ref              VARCHAR(120),
    expires_at              TIMESTAMP WITH TIME ZONE,
    created_at              TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),
    updated_at              TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    CONSTRAINT fk_approval_request_process FOREIGN KEY (process_id, process_created_at)
        REFERENCES tracker.process_instance (id, created_at) ON DELETE RESTRICT,
    CONSTRAINT chk_approval_request_type CHECK (request_type IN ('CONTROL_GATE', 'OVERRIDE', 'CONFIG_CHANGE')),
    CONSTRAINT chk_approval_request_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED', 'CANCELLED')),
    CONSTRAINT chk_approval_request_counts CHECK (required_approvals >= 1 AND approvals_received >= 0)
);

CREATE INDEX IF NOT EXISTS idx_approval_request_org_pending
    ON tracker.approval_request (org_id, created_at DESC, id DESC)
    WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_approval_request_org_process
    ON tracker.approval_request (org_id, process_id, created_at DESC);

-- Prevent post-creation tampering of approval_request binding fields; forbid DELETE/TRUNCATE
CREATE OR REPLACE FUNCTION tracker.enforce_approval_request_immutability()
RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'DELETE' OR TG_OP = 'TRUNCATE' THEN
        RAISE EXCEPTION 'tracker.approval_request is evidence and cannot be deleted or truncated';
    END IF;

    IF TG_OP = 'UPDATE' THEN
        IF NEW.id IS DISTINCT FROM OLD.id
           OR NEW.org_id IS DISTINCT FROM OLD.org_id
           OR NEW.process_id IS DISTINCT FROM OLD.process_id
           OR NEW.process_created_at IS DISTINCT FROM OLD.process_created_at
           OR NEW.hop_id IS DISTINCT FROM OLD.hop_id
           OR NEW.control_eval_id IS DISTINCT FROM OLD.control_eval_id
           OR NEW.request_type IS DISTINCT FROM OLD.request_type
           OR NEW.requested_by IS DISTINCT FROM OLD.requested_by
           OR NEW.required_approvals IS DISTINCT FROM OLD.required_approvals
           OR NEW.payload_hash IS DISTINCT FROM OLD.payload_hash
           OR NEW.reason_code IS DISTINCT FROM OLD.reason_code
           OR NEW.reason_text IS DISTINCT FROM OLD.reason_text
           OR NEW.ticket_ref IS DISTINCT FROM OLD.ticket_ref
           OR NEW.expires_at IS DISTINCT FROM OLD.expires_at
           OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
            RAISE EXCEPTION 'tracker.approval_request binding fields are immutable after creation';
        END IF;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_approval_request_immutable_row
    BEFORE UPDATE OR DELETE ON tracker.approval_request
    FOR EACH ROW EXECUTE FUNCTION tracker.enforce_approval_request_immutability();

CREATE TRIGGER trg_approval_request_immutable_truncate
    BEFORE TRUNCATE ON tracker.approval_request
    FOR EACH STATEMENT EXECUTE FUNCTION tracker.enforce_approval_request_immutability();

CREATE TABLE IF NOT EXISTS tracker.approval_decision (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id                  UUID NOT NULL,
    approval_request_id     UUID NOT NULL REFERENCES tracker.approval_request (id) ON DELETE RESTRICT,
    approver_id             VARCHAR(150) NOT NULL,
    decision                VARCHAR(20) NOT NULL,
    comment                 TEXT,
    decided_at              TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    CONSTRAINT uq_approval_decision_approver UNIQUE (approval_request_id, approver_id),
    CONSTRAINT chk_approval_decision_val CHECK (decision IN ('APPROVE', 'REJECT'))
);

CREATE OR REPLACE FUNCTION tracker.enforce_approval_sod()
RETURNS TRIGGER AS $$
DECLARE
    v_requested_by VARCHAR(150);
    v_req_org_id   UUID;
    v_process_id   UUID;
    v_status       VARCHAR(30);
    v_expires_at   TIMESTAMPTZ;
BEGIN
    SELECT requested_by, org_id, process_id, status, expires_at
    INTO v_requested_by, v_req_org_id, v_process_id, v_status, v_expires_at
    FROM tracker.approval_request
    WHERE id = NEW.approval_request_id
    FOR UPDATE;

    IF v_requested_by IS NULL THEN
        RAISE EXCEPTION 'Approval request % not found', NEW.approval_request_id;
    END IF;

    IF v_req_org_id <> NEW.org_id THEN
        RAISE EXCEPTION 'Approval decision org_id mismatch with request %', NEW.approval_request_id;
    END IF;

    IF v_status <> 'PENDING' THEN
        RAISE EXCEPTION 'Approval request % is not PENDING (current status: %)', NEW.approval_request_id, v_status;
    END IF;

    IF v_expires_at IS NOT NULL AND v_expires_at <= timezone('UTC', now()) THEN
        RAISE EXCEPTION 'Approval request % has expired at %', NEW.approval_request_id, v_expires_at;
    END IF;

    IF lower(trim(NEW.approver_id)) = lower(trim(v_requested_by)) THEN
        RAISE EXCEPTION 'Segregation of Duties violation: requester (%) cannot approve own request %', NEW.approver_id, NEW.approval_request_id;
    END IF;

    IF EXISTS (
        SELECT 1
        FROM tracker.audit_event ae
        WHERE ae.org_id = NEW.org_id
          AND ae.process_id = v_process_id
          AND lower(trim(ae.actor_id)) = lower(trim(NEW.approver_id))
          AND ae.action NOT IN ('AUDIT_VIEW', 'PROCESS_VIEW', 'APPROVAL_VIEW')
    ) THEN
        RAISE EXCEPTION 'Segregation of Duties violation: approver (%) previously acted on process %', NEW.approver_id, v_process_id;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_approval_decision_sod
    BEFORE INSERT ON tracker.approval_decision
    FOR EACH ROW EXECUTE FUNCTION tracker.enforce_approval_sod();

-- Automatically derive approval_request.approvals_received and status from recorded decisions
CREATE OR REPLACE FUNCTION tracker.rollup_approval_decision()
RETURNS TRIGGER AS $$
BEGIN
    IF NEW.decision = 'REJECT' THEN
        UPDATE tracker.approval_request
        SET status = 'REJECTED',
            updated_at = timezone('UTC', now())
        WHERE id = NEW.approval_request_id
          AND status = 'PENDING';
    ELSIF NEW.decision = 'APPROVE' THEN
        UPDATE tracker.approval_request
        SET approvals_received = approvals_received + 1,
            status = CASE WHEN approvals_received + 1 >= required_approvals THEN 'APPROVED' ELSE status END,
            updated_at = timezone('UTC', now())
        WHERE id = NEW.approval_request_id
          AND status = 'PENDING';
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_approval_decision_rollup
    AFTER INSERT ON tracker.approval_decision
    FOR EACH ROW EXECUTE FUNCTION tracker.rollup_approval_decision();

CREATE TRIGGER trg_approval_decision_immutable_row
    BEFORE UPDATE OR DELETE ON tracker.approval_decision
    FOR EACH ROW EXECUTE FUNCTION tracker.enforce_strict_append_only();

CREATE TRIGGER trg_approval_decision_immutable_truncate
    BEFORE TRUNCATE ON tracker.approval_decision
    FOR EACH STATEMENT EXECUTE FUNCTION tracker.enforce_strict_append_only();

-- 6. Detective Control Findings (SLA breaches, orphans, anomalies)
CREATE TABLE IF NOT EXISTS tracker.control_finding (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id              UUID NOT NULL,
    control_def_id      UUID REFERENCES tracker.control_definition (id) ON DELETE RESTRICT,
    process_id          UUID,
    hop_id              UUID,
    severity            VARCHAR(20) NOT NULL DEFAULT 'MEDIUM',
    status              VARCHAR(30) NOT NULL DEFAULT 'OPEN',
    summary             VARCHAR(500) NOT NULL,
    details_jsonb       JSONB NOT NULL DEFAULT '{}'::jsonb,
    owner_id            VARCHAR(150),
    due_at              TIMESTAMP WITH TIME ZONE,
    resolved_by         VARCHAR(150),
    resolved_at         TIMESTAMP WITH TIME ZONE,
    created_at          TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),
    updated_at          TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    CONSTRAINT chk_control_finding_severity CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    CONSTRAINT chk_control_finding_status CHECK (status IN ('OPEN', 'ACKNOWLEDGED', 'RESOLVED', 'FALSE_POSITIVE'))
);

CREATE INDEX IF NOT EXISTS idx_control_finding_org_open
    ON tracker.control_finding (org_id, severity, created_at DESC, id DESC)
    WHERE status IN ('OPEN', 'ACKNOWLEDGED');

CREATE INDEX IF NOT EXISTS idx_control_finding_org_process
    ON tracker.control_finding (org_id, process_id, created_at DESC)
    WHERE process_id IS NOT NULL;

-- Prevent deleting detective control findings (resolve/mark FALSE_POSITIVE via status instead)
CREATE OR REPLACE FUNCTION tracker.forbid_delete_or_truncate()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'Table %.% is evidence and cannot be %d', TG_TABLE_SCHEMA, TG_TABLE_NAME, lower(TG_OP);
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_control_finding_no_delete
    BEFORE DELETE ON tracker.control_finding
    FOR EACH ROW EXECUTE FUNCTION tracker.forbid_delete_or_truncate();

CREATE TRIGGER trg_control_finding_no_truncate
    BEFORE TRUNCATE ON tracker.control_finding
    FOR EACH STATEMENT EXECUTE FUNCTION tracker.forbid_delete_or_truncate();

-- Default & initial monthly partitions for audit_event and control_evaluation
CREATE TABLE IF NOT EXISTS tracker.audit_event_default
    PARTITION OF tracker.audit_event DEFAULT;

CREATE TABLE IF NOT EXISTS tracker.control_evaluation_default
    PARTITION OF tracker.control_evaluation DEFAULT;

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
            'CREATE TABLE IF NOT EXISTS tracker.audit_event_%s PARTITION OF tracker.audit_event FOR VALUES FROM (%L) TO (%L)',
            suffix, m_start, m_end
        );
        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS tracker.control_evaluation_%s PARTITION OF tracker.control_evaluation FOR VALUES FROM (%L) TO (%L)',
            suffix, m_start, m_end
        );
    END LOOP;
END $$;

-- Strict least-privilege grants (append-only on audit/evaluation/decision; no DELETE on evidence/controls)
GRANT SELECT, INSERT ON tracker.audit_event TO ${db_app_user};
REVOKE UPDATE, DELETE, TRUNCATE ON tracker.audit_event FROM ${db_app_user};
GRANT SELECT, INSERT ON tracker.audit_checkpoint TO ${db_app_user};
REVOKE UPDATE, DELETE, TRUNCATE ON tracker.audit_checkpoint FROM ${db_app_user};
GRANT SELECT, INSERT ON tracker.control_evaluation TO ${db_app_user};
REVOKE UPDATE, DELETE, TRUNCATE ON tracker.control_evaluation FROM ${db_app_user};
GRANT SELECT, INSERT ON tracker.approval_decision TO ${db_app_user};
REVOKE UPDATE, DELETE, TRUNCATE ON tracker.approval_decision FROM ${db_app_user};

GRANT SELECT, INSERT, UPDATE ON tracker.control_definition TO ${db_app_user};
REVOKE DELETE, TRUNCATE ON tracker.control_definition FROM ${db_app_user};
GRANT SELECT, INSERT, UPDATE ON tracker.approval_request TO ${db_app_user};
REVOKE DELETE, TRUNCATE ON tracker.approval_request FROM ${db_app_user};
GRANT SELECT, INSERT, UPDATE ON tracker.control_finding TO ${db_app_user};
REVOKE DELETE, TRUNCATE ON tracker.control_finding FROM ${db_app_user};
