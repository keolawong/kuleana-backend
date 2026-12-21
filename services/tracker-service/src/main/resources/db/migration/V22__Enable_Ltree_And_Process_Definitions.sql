-- V22__Enable_Ltree_And_Process_Definitions.sql
-- Enables ltree for materialized hierarchy paths and creates versioned process & DAG step definitions.

SET search_path TO tracker, public;

CREATE EXTENSION IF NOT EXISTS ltree;

-- 1. Versioned Process Definition (immutable once PUBLISHED)
CREATE TABLE IF NOT EXISTS tracker.process_definition (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id                  UUID NOT NULL,
    application_id          UUID REFERENCES tracker.application(id) ON DELETE RESTRICT,
    code                    VARCHAR(120) NOT NULL,
    name                    VARCHAR(255) NOT NULL,
    description             TEXT,
    version                 INT NOT NULL DEFAULT 1,
    status                  VARCHAR(30) NOT NULL DEFAULT 'DRAFT',
    default_sla_seconds     BIGINT,
    schema_jsonb            JSONB NOT NULL DEFAULT '{}'::jsonb,
    control_bindings_jsonb  JSONB NOT NULL DEFAULT '[]'::jsonb,
    is_active               BOOLEAN NOT NULL DEFAULT true,
    created_by              VARCHAR(150) NOT NULL,
    created_at              TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),
    updated_by              VARCHAR(150) NOT NULL,
    updated_at              TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    CONSTRAINT uq_process_definition_org_code_version UNIQUE (org_id, code, version),
    CONSTRAINT chk_process_definition_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'ARCHIVED')),
    CONSTRAINT chk_process_definition_version CHECK (version >= 1)
);

CREATE INDEX IF NOT EXISTS idx_process_definition_org_active
    ON tracker.process_definition (org_id, code, version DESC)
    WHERE is_active = true;

-- 2. Process Step Definitions (ordered hints + typed nodes for linear or DAG flows)
CREATE TABLE IF NOT EXISTS tracker.process_step_definition (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    process_def_id      UUID NOT NULL,
    step_key            VARCHAR(120) NOT NULL,
    name                VARCHAR(255) NOT NULL,
    description         TEXT,
    step_type           VARCHAR(30) NOT NULL DEFAULT 'TASK',
    seq_hint            INT NOT NULL DEFAULT 0,
    sla_seconds         BIGINT,
    config_jsonb        JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_by          VARCHAR(150) NOT NULL,
    created_at          TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),
    updated_by          VARCHAR(150) NOT NULL,
    updated_at          TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    CONSTRAINT fk_process_step_def_process_def FOREIGN KEY (process_def_id)
        REFERENCES tracker.process_definition (id) ON DELETE RESTRICT,
    CONSTRAINT uq_process_step_def_key UNIQUE (process_def_id, step_key),
    CONSTRAINT chk_process_step_def_type CHECK (step_type IN ('TASK', 'GATE', 'SUBPROCESS', 'SYSTEM'))
);

CREATE INDEX IF NOT EXISTS idx_process_step_def_process_seq
    ON tracker.process_step_definition (process_def_id, seq_hint);

-- 3. Process Step Edges (supports linear sequences, conditional branches, parallel joins, and loops)
CREATE TABLE IF NOT EXISTS tracker.process_step_edge (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    process_def_id      UUID NOT NULL,
    from_step_id        UUID NOT NULL,
    to_step_id          UUID NOT NULL,
    edge_type           VARCHAR(30) NOT NULL DEFAULT 'SEQUENCE',
    condition_expr      TEXT,
    priority            INT NOT NULL DEFAULT 0,
    created_at          TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT timezone('UTC', now()),

    CONSTRAINT fk_process_step_edge_def FOREIGN KEY (process_def_id)
        REFERENCES tracker.process_definition (id) ON DELETE RESTRICT,
    CONSTRAINT fk_process_step_edge_from FOREIGN KEY (from_step_id)
        REFERENCES tracker.process_step_definition (id) ON DELETE RESTRICT,
    CONSTRAINT fk_process_step_edge_to FOREIGN KEY (to_step_id)
        REFERENCES tracker.process_step_definition (id) ON DELETE RESTRICT,
    CONSTRAINT uq_process_step_edge UNIQUE (process_def_id, from_step_id, to_step_id, edge_type),
    CONSTRAINT chk_process_step_edge_type CHECK (edge_type IN ('SEQUENCE', 'BRANCH', 'PARALLEL_JOIN', 'LOOP'))
);

CREATE INDEX IF NOT EXISTS idx_process_step_edge_from
    ON tracker.process_step_edge (process_def_id, from_step_id, priority);

GRANT SELECT, INSERT, UPDATE, DELETE ON tracker.process_definition TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON tracker.process_step_definition TO ${db_app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON tracker.process_step_edge TO ${db_app_user};
