# Runbook: Tracker Deploy, Operations & Audit Incident Response

Applies to `kuleana-tracker-service` (`:8082`) and `kuleana-tracker-ui` (`:3001`, gateway `http://localhost:8080/tracker/`) on Docker network `kuleana-backend_kuleana-net`, backed by Neon PostgreSQL (`tracker` schema).

---

## 1. Neon PostgreSQL Role Setup (Required Before Prod Deploy)

`V24`, `V25`, and `R__grant_role_permissions.sql` enforce strict separation of duties between **three** PostgreSQL roles. The runtime app role must **never** own tables or hold `UPDATE` privileges on `audit_event`.

| Role | Responsibility | Key Grants |
| :--- | :--- | :--- |
| Migration owner (`neondb_owner`) | Runs Flyway `V1`–`V33` + `R__` | Owns all `tracker.*` tables & triggers |
| Runtime app (`tracker_app`) | Spring Data JPA / API traffic | CRUD on operational tables; `SELECT, INSERT` only on `audit_event*`, `audit_checkpoint`, `control_evaluation*`, `approval_decision`; `DELETE, TRUNCATE` revoked on evidence tables; `SELECT`-only on `auth` |
| Audit sealer (`tracker_audit_sealer`) | Async hash-chain sealer (`AuditSealerConfig`) | `SELECT` + column-level `UPDATE (seq, prev_hash, hash, sealed_at)` on `audit_event*` where `hash IS NULL`; `INSERT` on `audit_checkpoint` |

`scripts/db/bootstrap-service-accounts.sql` creates `tracker_audit_sealer` as `NOLOGIN` by default. Enable `LOGIN` with a strong password in Neon before deploying `prod`:

```sql
ALTER ROLE tracker_audit_sealer WITH LOGIN PASSWORD '<CSPRNG_SECRET>';
-- Re-run Flyway repeatable migration R__grant_role_permissions.sql after creating/enabling the role
-- so conditional grants apply automatically.
```

> **Shared-role guard:** `R__grant_role_permissions.sql` only revokes `auth.*` write privileges when `${db_app_user}` is **not** in `('kule_app_rw', 'kule_auth_rw')`, so shared `kule_app_rw` deployments do not break `auth-service` writes.

---

## 2. Required Secrets & Environment Variables

Never commit real secrets. Configure these in `.env` (local) or GCP Secret Manager (Cloud Run):

- **Database:** `DB_HOST`, `DB_NAME`, `DB_SSLMODE`, `DB_MIGRATION_USER`, `DB_MIGRATION_PASSWORD`
- **App role:** `DB_TRACKER_APP_USER`, `DB_TRACKER_APP_PASSWORD` (note: legacy local `.env` may only have `DB_APP_USER`/`DB_APP_PASSWORD` — add per-service keys from `.env.example`)
- **Audit sealer role:** `DB_SEALER_URL`, `DB_SEALER_USER` (`tracker_audit_sealer`), `DB_SEALER_PASSWORD`
- **Auth & Internal Webhooks:**
  - `auth-service` signing keys (outside local/test profiles): `AUTH_JWT_PRIVATE_KEY_PEM`, `AUTH_JWT_PUBLIC_KEY_PEM`, `AUTH_JWT_KEY_ID`
  - `AUTH_JWKS_URI` (defaults to `http://auth-service:8081/.well-known/jwks.json` in Docker Compose; RS256 public keys)
  - **`INTERNAL_TASK_API_KEY`** and **`INTERNAL_SERVICE_KEY`** (mandatory fail-fast in `docker-compose.yml`; min 16 chars, recommend 32-byte CSPRNG; `/api/internal/**` accepts `X-Internal-Service-Key`, `X-Internal-Task-Key`, or `X-Internal-Api-Key`)
  - **`AUDIT_IP_HMAC_KEY`**: HMAC-SHA256 secret used by `tracker-service` `PiiRedactor.redactIp()` (minimum 32 random bytes in Test/Prod; defaults to a local dev placeholder in `docker-compose.yml`).
  - **`TRACKER_BASE_URL`**: Internal service URL (default `http://tracker-service:8082` in `docker-compose.yml`) wired into `auth-service`, `assets-service`, `intake-service`, and `ringside-service` for `/api/internal/ingest/**` calls.
  - `security.revocation.allow-noop: false` is enforced in `application-prod.yaml` (fail-closed token revocation).
- **Flyway Role Placeholder:** `docker-compose.yml` passes `SPRING_FLYWAY_PLACEHOLDERS_DB_APP_USER` from `DB_TRACKER_APP_USER` (falling back to `DB_APP_USER`).
- **CORS:** `CORS_ALLOWED_ORIGINS` (must include `http://localhost:8080` and `http://localhost:3001` for local Docker UI)

### Prod Fail-Fast Checks
When `SPRING_PROFILES_ACTIVE=prod`:
1. `AuditSealerConfig` **throws `IllegalStateException` at startup** if `tracker.audit.sealer.{url,username,password}` are blank/missing (no fallback to `tracker_app`).
2. `InternalTaskController` (`@PostConstruct`) **fails fast** if `security.internal-task-api-key` is missing.
3. `springdoc.api-docs.enabled` and `springdoc.swagger-ui.enabled` are `false`, and `SecurityConfig` sets `.denyAll()` on `/v3/api-docs/**` and `/swagger-ui/**`.

---

## 3. Clean Build & Local Docker Deploy

Always run `clean` before `bootJar` to avoid stale JARs in `services/tracker-service/build/libs/`:

```powershell
Set-Location h:\git\kuleana-backend
.\gradlew.bat :services:tracker-service:clean :services:tracker-service:bootJar -x test --no-daemon

# Confirm V22–V33 and R__grant_role_permissions.sql are packaged
jar tf services\tracker-service\build\libs\tracker-service-1.1.0-SNAPSHOT.jar | Select-String "migration"

# Rebuild & restart tracker backend + UI
docker compose up -d --build --no-deps tracker-service kule-tracker
```

> **Note:** On Windows drives where `pnpm` symlinks fail, `kuleana-frontend/docker/Dockerfile.tracker` uses `pnpm install --no-frozen-lockfile --filter kule-tracker...`. Once `pnpm-lock.yaml` is regenerated with `importers["apps/kule-tracker"]`, switch it back to `--frozen-lockfile`.

---

## 4. Verify Flyway `v33`, Health & Edge Security

- **`V29__seed_global_process_definitions_and_align_audit_entity_id.sql`:** Idempotently aligns `tracker.audit_event.entity_id` to `VARCHAR(160)` (converting from `V24` `UUID` if present) and seeds 9 global `PUBLISHED` (`org_id IS NULL`) process definitions (`USER_LIFECYCLE`, `REGISTRATION_LIFECYCLE`, `ASSET_LIFECYCLE`, `ASSET_ACTION`, `CREDIT_REPORT_LIFECYCLE`, `DEVICE_LIFECYCLE`, `DIVISION_LIFECYCLE`, `BRACKET_LIFECYCLE`, `MATCH_LIFECYCLE`).
- **`V30__seed_operation_and_tournament_lifecycles.sql`:** Seeds global `PUBLISHED` root definitions `OPERATION_LIFECYCLE` and `TOURNAMENT_LIFECYCLE` (with step definitions and linear `SEQUENCE` edges).
- **`V31__add_profile_updated_and_password_reset_lifecycle.sql`:** Adds `PROFILE_UPDATED` to global `USER_LIFECYCLE` and seeds global `PUBLISHED` child `PASSWORD_RESET_LIFECYCLE` (`REQUESTED` branching to `COMPLETED`, `EXPIRED`, `FAILED`).
- **`V32__seed_form_lifecycle_and_registration_draft_step.sql`:** Seeds global `PUBLISHED` root `FORM_LIFECYCLE` (`CREATED` → `DRAFT_SAVED` → `AGREEMENT_UPDATED` → `PRICING_UPDATED` → `PUBLISHED` → `ARCHIVED`) and adds `DRAFT_SAVED` → `SUBMITTED` to `REGISTRATION_LIFECYCLE`.
- **`V33__seed_organization_and_user_access_lifecycles.sql`:** Seeds global `PUBLISHED` root `ORGANIZATION_LIFECYCLE` (`CREATED`, `CONFIGURED`, `APPS_UPDATED`, `SUSPENDED`, `REACTIVATED`) and child `USER_ACCESS_LIFECYCLE` (`PROVISIONED`, `GROUPS_UPDATED`, `REVOKED`), completing all **15** canonical lifecycles.

> **Pre-existing DB note:** Legacy migrations `V15`–`V20` and `V28` were updated with idempotent `DO $$` / `to_regclass(...)` / `pg_roles` guards so fresh DBs work cleanly when `auth-service` V6+ runs first. On older DBs where `V15`–`V20` or `V28` already ran, execute `flyway repair` once due to checksum changes.

```bash
# 1. Confirm Flyway migrated tracker schema to v33
docker logs kuleana-tracker-service --tail 80 | grep -iE "Flyway|DbMigrate|version|ensure_monthly_partitions"

# 2. Backend health, readiness & liveness (bound to 127.0.0.1:8082 in Docker Compose)
curl -sf http://127.0.0.1:8082/actuator/health
curl -sf http://127.0.0.1:8082/actuator/health/readiness
curl -sf http://127.0.0.1:8082/actuator/health/liveness

# 3. Gateway UI (HTTP 200), direct UI (HTTP 200), and Nginx internal-route block (HTTP 403)
curl -s -o /dev/null -w "gateway /tracker/ -> %{http_code}\n" http://localhost:8080/tracker/
curl -s -o /dev/null -w "direct :3001/     -> %{http_code}\n" http://localhost:3001/
curl -s -o /dev/null -w "internal block    -> %{http_code}\n" -X POST http://localhost:8080/api/internal/tasks/sweep-landing-zone
```

---

## 5. Monthly Partition Management & Cold Archival

Partitioned tables: `process_instance`, `process_hop`, `audit_event`, `control_evaluation`.

- **Pre-create upcoming partitions:** Run quarterly/monthly via Cloud Scheduler or DBA console:
  ```sql
  SELECT tracker.ensure_monthly_partitions(3);
  ```
  The function creates future monthly partitions and re-applies append-only grants on new `audit_event` and `control_evaluation` partitions.
- **Cold archival (>1 year):**
  1. Export partition to GCS Parquet with a signed SHA-256 manifest.
  2. Retain `tracker.audit_checkpoint` rows **indefinitely**.
  3. Detach safely with `ALTER TABLE tracker.<parent> DETACH PARTITION tracker.<part> CONCURRENTLY;` before dropping.

---

## 6. Cloud Tasks & `DEAD_LETTER` Triage

Batch ingestion (`POST /api/v2/ingest/events/bulk`) enqueues 1 Cloud Task per batch to `/api/internal/tasks/process-batch/{batchId}`. Records failing 5 retries transition to `DEAD_LETTER`.

```sql
-- Inspect dead-lettered ingestion records
SELECT id, org_id, batch_id, idempotency_key, retry_count, error_message, updated_at
FROM tracker.tracking_landing_zone
WHERE status = 'DEAD_LETTER'
ORDER BY updated_at DESC
LIMIT 50;

-- Reset fixed records for reprocessing
UPDATE tracker.tracking_landing_zone
SET status = 'LANDED', retry_count = 0, error_message = NULL, updated_at = NOW()
WHERE id = '<UUID>';
```

Trigger the sweeper webhook (accepts `X-Internal-Service-Key`, `X-Internal-Task-Key`, or `X-Internal-Api-Key`; 16-char minimum):

```powershell
Invoke-RestMethod -Uri "http://localhost:8082/api/internal/tasks/sweep-landing-zone" `
  -Method POST -Headers @{ "X-Internal-Task-Key" = $env:INTERNAL_TASK_API_KEY }
```

---

## 7. Audit Hash-Chain Verification & Tamper Incident Response

The nightly ShedLock job (`tracker_nightly_audit_verify`, default `0 0 2 * * *`) verifies each org's sealed hash chain and opens a `CRITICAL` `control_finding` on failure.

**Manual Verification:**
```powershell
Invoke-RestMethod -Uri "http://localhost:8082/api/v2/audit/verify?from=1" `
  -Headers @{ Authorization = "Bearer <AUDITOR_JWT>"; "X-Org-Id" = "<ORG_UUID>" }
```

**If `intact: false` (Tamper Alert):**
1. **Freeze & Preserve:** Record `firstBrokenSeq`, `detail`, and `latestHashHex`. Do **not** run manual `UPDATE`/`DELETE` on `audit_event`.
2. **Export Evidence:** Call `POST /api/v2/audit/exports` for `[firstBrokenSeq - 10, latest]` and archive the JSONL + `manifestSha256`.
3. **Compare Checkpoints:** Cross-check `tracker.audit_checkpoint.merkle_root` against off-DB GCS retention-locked checkpoints.
4. **Rotate & Investigate:** Check DB role audit logs for unauthorized `tracker_audit_sealer` or `neondb_owner` sessions; rotate `DB_SEALER_PASSWORD`, `DB_MIGRATION_PASSWORD`, and `INTERNAL_TASK_API_KEY`.
5. **Re-verify:** Confirm `GET /api/v2/audit/verify` status and track resolution in the `CRITICAL` `control_finding` record.

---

## 8. Known Troubleshooting Issues

| Symptom | Cause | Fix |
| :--- | :--- | :--- |
| `IllegalStateException: tracker.audit.sealer.* must be configured in prod profile` | Missing sealer DB creds in `prod` | Provision `tracker_audit_sealer` role in Neon and set `DB_SEALER_URL`/`DB_SEALER_USER`/`DB_SEALER_PASSWORD` |
| `audit_event` sealing fails with permission denied / trigger exception | Sealer connected as `tracker_app` instead of `tracker_audit_sealer` | Verify `DB_SEALER_USER=tracker_audit_sealer` and re-run `R__grant_role_permissions.sql` |
| `kuleana-tracker-ui` restart loop: `duplicate "proxy_read_timeout"` | `nginx-tracker.conf` included `proxy_params.conf` AND redeclared `proxy_read_timeout` | Inline SSE proxy headers in `location = /api/v2/events/stream` (already fixed in `docker/nginx-tracker.conf`) |
| `ERR_PNPM_PACKAGE_MANAGER_NO_IMPORTER` during Docker build | `pnpm-lock.yaml` lacks `importers["apps/kule-tracker"]` | Keep `--no-frozen-lockfile` in `Dockerfile.tracker` until lockfile is regenerated |
| `docker compose` interpolation errors for `DB_*_APP_USER` / `INTERNAL_TASK_API_KEY` / `INTERNAL_SERVICE_KEY` | Legacy `.env` missing required fail-fast keys | Populate all keys from `.env.example` (including `DB_TRACKER_APP_*`, `DB_SEALER_*`, `JWT_SECRET`, `INTERNAL_TASK_API_KEY`, `INTERNAL_SERVICE_KEY`) |
| Flyway checksum mismatch on `V15`–`V20` or `V28` | Pre-existing DB migrated prior to idempotent guards | Run `flyway repair` once against the `tracker` schema |
