# Tracker Service (`tracker-service`)

Process tracking, hierarchical step/hop orchestration, preventative & detective controls, and tamper-evident audit ledger service for Kuleana Systems (Java 25 / Spring Boot 4 / PostgreSQL `tracker` schema, port `8082`).

UI partner: standalone **`apps/kule-tracker`** (`http://localhost:3001`, gateway `http://localhost:8080/tracker/`), with backward-compatible v1 `/api/tracking/status` shim for `assets-service` (`kule-assets`).

---

## Architecture Overview

- **Versioned Definitions (`V22`):** Immutable `process_definition` (`UNIQUE(org_id, code, version)`), `process_step_definition`, and `process_step_edge` (`SEQUENCE | BRANCH | PARALLEL_JOIN | LOOP`) — edits always publish `v+1` so historical instances remain reproducible.
- **N-Level Process Hierarchy & Hops (`V23`):** Monthly `RANGE (created_at)`-partitioned `process_instance` and `process_hop` using time-ordered **UUIDv7** primary keys (`UuidV7`), `root_process_id`, `parent_process_id`, `parent_hop_id`, `depth`, and PostgreSQL `ltree` `path` (GiST-indexed for subtree queries).
- **Tamper-Evident Audit Ledger (`V24`):** Monthly `RANGE (occurred_at)`-partitioned `audit_event` with write-time PII/secret redaction (`PiiRedactor`), same-transaction `audit_outbox` enqueue, async per-org SHA-256 hash-chain sealing (`hash = SHA-256(prev_hash || canonical_json)`), and Merkle-root `audit_checkpoint` records.
  - Database-level WORM triggers block `DELETE`/`TRUNCATE` and mutation of sealed rows (`hash IS NOT NULL`).
  - Runtime role (`tracker_app`) has `INSERT, SELECT` only on audit tables; sealing `UPDATE` is isolated to the dedicated **`tracker_audit_sealer`** PostgreSQL role (`AuditSealerConfig`).
- **Controls, Four-Eyes & Overrides (`V24`):**
  - **Preventative:** State-machine guards, parent-child invariants (blocks completing a parent with open children; blocks spawning a child under a `CANCELLED` parent), and `PRE_TRANSITION` control rules (`BLOCK` / `ROUTE_TO_APPROVAL`).
  - **Detective:** ShedLock-coordinated jobs (`DetectiveControlsScheduler`) scan SLA breaches, stalled hops, and orphaned children under cancelled parents, plus nightly hash-chain verification, opening `control_finding` records.
  - **Four-Eyes / SoD:** `approval_request` binds a SHA-256 `payload_hash` (preventing swap-after-approval). `approval_decision` enforces `approver ≠ requested_by` AND `approver ∉ prior process actors` at both service and DB trigger levels.
  - **Overrides:** Require `reason_code` (`CUSTOMER_ESCALATION | SYSTEM_ERROR | REGULATORY | DATA_CORRECTION | EMERGENCY`), justification (`>=10` chars), and `ticket_ref`, always routed through four-eyes approval (`emergencyBreakGlass` sets a 24h window).
- **High-Volume Ingestion & CQRS (`V25`, `V29`–`V30`):**
  - `POST /api/v2/ingest/events` & `/bulk` (max 500/req), `POST /api/v2/ingest/audit`, and internal service-to-service routes (`POST /api/internal/ingest/events`, `/events/bulk`, `/audit`) route through `BatchIngestService`.
  - **Upsert-by-`externalId` & parent linking:** `BatchIngestService` resolves existing processes by `(orgId, processDefCode, externalId)` to append hops/transitions without duplicating root instances, and supports parent linking via `parentProcessDefCode` + `parentExternalId` (or explicit `parentProcessId`).
  - **Write-time PII hardening (`PiiRedactor`):** `SENSITIVE_KEYS` blocks credentials, financial/contact PII, plus `firstname`/`first_name`, `lastname`/`last_name`, `fullname`/`full_name`, `name`, `guardian`, `minor`, `signature`, `esign`, `emergencycontact`/`emergency_contact`, and `notes`. `redactIp()` hashes IPs via HMAC-SHA256 using `AUDIT_IP_HMAC_KEY`.
  - **Global `PUBLISHED` lifecycle seeds (`V29`–`V30`):** 11 canonical definitions (`org_id IS NULL`, `status = 'PUBLISHED'`) across all services, including root-to-child trees for `OPERATION_LIFECYCLE` (`ASSET_LIFECYCLE` → `ASSET_ACTION`, `CREDIT_REPORT_LIFECYCLE`) and `TOURNAMENT_LIFECYCLE` (`DIVISION_LIFECYCLE` → `BRACKET_LIFECYCLE` → `MATCH_LIFECYCLE`).
  - Pre-aggregated `dashboard_kpi_snapshot` and `dashboard_metrics_hourly` back `GET /api/v2/metrics/summary` without `COUNT(*)` scans.
  - All v2 list endpoints use Base64URL **keyset cursor pagination** (`KeysetCursor`, `(timestamp, id)` — zero `OFFSET` queries).

---

## Canonical RBAC & Security

Every `/api/v2/**` endpoint requires a canonical permission check (`TrackerAccessService` + fail-closed `@RequiresAccess`) and strict `org_id` tenant scoping via `OrgContextHolder` (`X-Org-Id` validated against JWT `org_id` / `org_roles` claims; RS256 JWKS via `AUTH_JWKS_URI`, `security.revocation.allow-noop: false` in `prod`).

| Role | Permissions |
| :--- | :--- |
| `VIEWER` | `PROCESS_READ`, `CONTROL_READ`, `DEFINITION_READ` |
| `OPERATOR` | `VIEWER` + `PROCESS_WRITE`, `PROCESS_TRANSITION`, `PROCESS_OVERRIDE_REQUEST`, `INGEST_WRITE` |
| `CONTROL_APPROVER` | `PROCESS_READ`, `CONTROL_READ`, `DEFINITION_READ`, `APPROVAL_DECIDE` |
| `AUDITOR` | `PROCESS_READ`, `CONTROL_READ`, `DEFINITION_READ`, `AUDIT_READ`, `AUDIT_VERIFY`, `AUDIT_EXPORT` |
| `ADMIN` | `OPERATOR` + `CONTROL_MANAGE`, `DEFINITION_MANAGE` (no `AUDIT_MUTATE`, no `APPROVAL_DECIDE`) |

**Segregation of Duties (SoD) Guardrails:**
- `AUDITOR` cannot be combined with `OPERATOR`, `CONTROL_APPROVER`, or `ADMIN` (including `SUPERADMIN`).
- `SUPERADMIN` never receives `APPROVAL_DECIDE` via bypass (four-eyes always enforced).
- `/api/internal/**` is authenticated by `InternalServiceAuthFilter` (`ROLE_SERVICE`) using constant-time verification (`InternalApiKeyValidator`, 16-char minimum length). Accepts `X-Internal-Service-Key` as well as backwards-compatible `X-Internal-Task-Key` and `X-Internal-Api-Key`.
- Swagger/OpenAPI endpoints are `denyAll()` unless `springdoc.swagger-ui.enabled=true` (disabled in `prod`).
- `AUDIT_READ`, `AUDIT_VERIFY`, and `AUDIT_EXPORT` actions are themselves recorded as `audit_event` rows.

---

## API Reference

### v2 Endpoints (`/api/v2/**`)
- **Ingestion:** `POST /api/v2/ingest/events`, `POST /api/v2/ingest/events/bulk` (max 500/req), `POST /api/v2/ingest/audit` (`202 Accepted`; supports upsert-by-`externalId` and parent linking via `parentProcessDefCode` + `parentExternalId`).
- **Processes & Hierarchy:**
  - `GET /api/v2/processes` (cursor-paged; filters: `status`, `controlState`, `owner`, `hop`, `rootOnly`, `q`, `from`, `to`)
  - `GET /api/v2/processes/{id}`
  - `GET /api/v2/processes/{id}/children` (cursor-paged)
  - `POST /api/v2/processes/{id}/children` (spawn child process)
  - `GET /api/v2/processes/{id}/steps` (hop executions)
  - `POST /api/v2/processes/{id}/transitions` (`START | ADVANCE | RETRY | COMPLETE | FAIL | CANCEL | SKIP`)
  - `POST /api/v2/processes/{id}/overrides` (four-eyes override request)
- **Definitions:** `GET /api/v2/definitions`, `GET /api/v2/definitions/{id}`, `POST /api/v2/definitions` (publishes `v+1`).
- **Controls & Approvals:**
  - `GET /api/v2/approvals` (cursor-paged; filter `status`)
  - `POST /api/v2/approvals/{id}/decision` (enforces SoD + payload hash match)
  - `GET /api/v2/controls/findings` (cursor-paged; filters `status`, `severity`)
- **Audit Ledger:**
  - `GET /api/v2/audit/events` (cursor-paged; filters `processId`, `rootProcessId`, `actor`, `action`)
  - `GET /api/v2/audit/verify?from=&to=` (recomputes SHA-256 chain; returns `intact`, `firstBrokenSeq`, `detail`)
  - `POST /api/v2/audit/exports` (JSONL or CSV with SHA-256 manifest)
- **Dashboard & Live Stream:**
  - `GET /api/v2/metrics/summary` (KPI snapshot + 24h hourly throughput)
  - `GET /api/v2/events/stream` (SSE with `Last-Event-ID` resume and 25s heartbeats)

### Internal Webhooks (`/api/internal/**`, `X-Internal-Service-Key` / `X-Internal-Task-Key` / `X-Internal-Api-Key` required)
- **Service-to-service ingestion** (`ROLE_SERVICE` + required `X-Org-Id` header):
  - `POST /api/internal/ingest/events` (single lifecycle event)
  - `POST /api/internal/ingest/events/bulk` (max 500 events/req)
  - `POST /api/internal/ingest/audit` (audit-only record written to `audit_event`)
- **Task webhooks:**
  - `POST /api/internal/tasks/process-batch/{batchId}` (batch `SKIP LOCKED` worker)
  - `POST /api/internal/tasks/process-landing-zone/{id}` (legacy single-record worker)
  - `POST /api/internal/tasks/sweep-landing-zone` (stale record sweeper)

### Legacy v1 Compatibility Shim
- `/api/tracking/status`, `/api/tracking/status/bulk`, and `/api/tracking/landing-zone/**` remain intact for `assets-service` backward compatibility.

---

## Flyway Migrations (`V1`–`V30`, `src/main/resources/db/migration/`)

| Migration | Purpose |
| :--- | :--- |
| `V22__Enable_Ltree_And_Process_Definitions.sql` | Enables `ltree`; creates `process_definition`, `process_step_definition`, `process_step_edge` |
| `V23__Create_Partitioned_Process_Instance_And_Hops.sql` | Monthly range-partitioned `process_instance` & `process_hop`, GiST/BRIN/partial indexes |
| `V24__Create_Audit_Ledger_And_Controls.sql` | Partitioned `audit_event`, `audit_checkpoint`, WORM & SoD triggers, control/approval tables |
| `V25__Create_Dashboard_Rollups_And_Partition_Manager.sql` | `audit_outbox`, `stream_event`, KPI/hourly rollups, `tracking_landing_zone` batch cols, `ensure_monthly_partitions()` |
| `V26__Backfill_Legacy_Flows_To_Process_Model.sql` | Idempotent CTE-based backfill from legacy `flow*` tables (zero hardcoded UUIDs) |
| `V27__Allow_Global_Process_And_Control_Definitions.sql` | Allows global (null `org_id`) process and control definitions |
| `V28__reconcile_orgs_and_drop_legacy_tables.sql` | Reconciles org references and drops legacy tables |
| `V29__seed_global_process_definitions_and_align_audit_entity_id.sql` | Idempotently aligns `audit_event.entity_id` to `VARCHAR(160)` and seeds 9 global `PUBLISHED` lifecycles (`USER_LIFECYCLE`, `REGISTRATION_LIFECYCLE`, `ASSET_LIFECYCLE`, `ASSET_ACTION`, `CREDIT_REPORT_LIFECYCLE`, `DEVICE_LIFECYCLE`, `DIVISION_LIFECYCLE`, `BRACKET_LIFECYCLE`, `MATCH_LIFECYCLE`) |
| `V30__seed_operation_and_tournament_lifecycles.sql` | Seeds global `PUBLISHED` root definitions `OPERATION_LIFECYCLE` and `TOURNAMENT_LIFECYCLE` (with step definitions and linear `SEQUENCE` edges) completing all 11 canonical lifecycles |
| `R__grant_role_permissions.sql` | Repeatable least-privilege grants for runtime role (shared-role guard skips `auth` revokes for `kule_app_rw`/`kule_auth_rw`) and `tracker_audit_sealer` |

> **Pre-existing DB note:** Legacy migrations `V15`–`V20` and `V28` include idempotent guards for fresh DBs; run `flyway repair` once on older DBs where they already executed.

---

## Local Run & Testing

```powershell
Set-Location h:\git\kuleana-backend

# Run unit & slice tests (66 tests: RBAC/SoD, hash-chain tamper detection, transitions, cursor pagination, v1 compat)
.\gradlew.bat :services:tracker-service:test --no-daemon

# Clean build executable JAR
.\gradlew.bat :services:tracker-service:clean :services:tracker-service:bootJar -x test --no-daemon
```

See [Tracker Docker & Production Runbook](../../docs/runbooks/tracker-deploy.md) for Neon role provisioning, secrets, partition maintenance, `DEAD_LETTER` triage, and tamper incident response.
