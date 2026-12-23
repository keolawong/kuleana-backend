# Database Credentials & Service Account Setup (Neon PostgreSQL)

Guide for provisioning PostgreSQL service accounts (`kule_app_rw` and `kule_app_ro`) and configuring local/cloud database credentials for Kuleana Backend across **Dev**, **Test**, and **Prod**.

---

## 1. Security Rules

- **Never commit `.env` or real passwords to git.** `.env` is gitignored and exists only on your local machine.
- **Local Dev:** Store credentials in `kuleana-backend/.env` (copied from `.env.example`).
- **Test & Prod (Cloud Run):** Store credentials in **Google Cloud Secret Manager** and inject them as environment variables on Cloud Run — never in repo files or Docker images.
- **Least Privilege:**
  - `neondb_owner` — Flyway DDL migrations and one-time role bootstrap only.
  - `kule_app_rw` — Runtime API Read-Write service account (WORM-restricted on immutable audit tables: `SELECT, INSERT` only on `auth.access_audit_log`, `tracker.audit_event*`, `tracker.audit_checkpoint`, `tracker.control_evaluation*`, `tracker.approval_decision`).
  - `kule_app_ro` — Read-Only account for reporting, BI, and support queries (`SELECT` only).

---

## 2. Neon Endpoints

All environments use database `neondb` with `sslmode=require`.

| Environment | Neon Pooled Host (`DB_HOST`) | Database | SSL Mode |
| :--- | :--- | :--- | :--- |
| **Dev** | `ep-steep-star-bfcxr19a-pooler.c-5.us-west-2.aws.neon.tech` | `neondb` | `require` |
| **Test** | `ep-little-art-bf4np09s-pooler.c-5.us-west-2.aws.neon.tech` | `neondb` | `require` |
| **Prod** | `ep-jolly-forest-bfpbi6s9-pooler.c-5.us-west-2.aws.neon.tech` | `neondb` | `require` |

- **JDBC URL format** (constructed automatically by `docker-compose.yml` / `application.yaml`):
  - Runtime: `jdbc:postgresql://${DB_HOST}/${DB_NAME}?sslmode=require&currentSchema=<schema>`
  - Flyway: `jdbc:postgresql://${DB_HOST}/${DB_NAME}?sslmode=require`
- **PgBouncer (`-pooler`) note for Flyway:** Neon's `-pooler` host is ideal for runtime API traffic. If Flyway advisory locks ever stall on transaction-pooled connections, set `SPRING_FLYWAY_URL` explicitly to the **direct (non-`-pooler`)** Neon host (same hostname with `-pooler` removed).

---

## 3. Step 1 — Bootstrap Service Accounts (`kule_app_rw` & `kule_app_ro`)

Run `scripts/db/bootstrap-service-accounts.sql` **once per environment** (Dev, Test, Prod) as `neondb_owner`. The script is fully idempotent and automatically configures schema `USAGE`, table/sequence grants, `ALTER DEFAULT PRIVILEGES FOR ROLE neondb_owner`, and WORM audit revokes.

> **Tip:** Generate strong random passwords (32+ chars) for `RW_PW` and `RO_PW` and save them in your password manager / GCP Secret Manager before running.

### Windows PowerShell (Docker `postgres:16-alpine`)

```powershell
$NEON_HOST = "ep-steep-star-bfcxr19a-pooler.c-5.us-west-2.aws.neon.tech"
$OWNER_PW  = "<NEONDB_OWNER_PASSWORD>"
$RW_PW     = "<STRONG_KULE_APP_RW_PASSWORD>"
$RO_PW     = "<STRONG_KULE_APP_RO_PASSWORD>"

Get-Content scripts\db\bootstrap-service-accounts.sql -Raw | docker run --rm -i `
  -e PGPASSWORD="$OWNER_PW" `
  postgres:16-alpine `
  psql "host=$NEON_HOST dbname=neondb user=neondb_owner sslmode=require" `
  -v rw_password="$RW_PW" `
  -v ro_password="$RO_PW"
```

### macOS / Linux Bash (Docker `postgres:16-alpine`)

```bash
NEON_HOST="ep-steep-star-bfcxr19a-pooler.c-5.us-west-2.aws.neon.tech"
OWNER_PW="<NEONDB_OWNER_PASSWORD>"
RW_PW="<STRONG_KULE_APP_RW_PASSWORD>"
RO_PW="<STRONG_KULE_APP_RO_PASSWORD>"

docker run --rm -i \
  -e PGPASSWORD="$OWNER_PW" \
  postgres:16-alpine \
  psql "host=$NEON_HOST dbname=neondb user=neondb_owner sslmode=require" \
  -v rw_password="$RW_PW" \
  -v ro_password="$RO_PW" \
  < scripts/db/bootstrap-service-accounts.sql
```

### Native `psql` (any OS with `psql` installed)

```bash
psql "postgresql://neondb_owner:<NEONDB_OWNER_PASSWORD>@<NEON_HOST>/neondb?sslmode=require" \
  -v rw_password="<STRONG_KULE_APP_RW_PASSWORD>" \
  -v ro_password="<STRONG_KULE_APP_RO_PASSWORD>" \
  -f scripts/db/bootstrap-service-accounts.sql
```

---

## 4. Step 2 — Configure Local `.env`

From the `kuleana-backend` repository root:

```powershell
# PowerShell
Copy-Item .env.example .env
```

```bash
# macOS / Linux
cp .env.example .env
```

Edit `.env` and populate the required database variables:

| Variable | Value | Purpose |
| :--- | :--- | :--- |
| `DB_HOST` | `ep-steep-star-bfcxr19a-pooler.c-5.us-west-2.aws.neon.tech` | Neon host (Dev by default locally) |
| `DB_NAME` | `neondb` | PostgreSQL database name |
| `DB_SSLMODE` | `require` | Enforce TLS to Neon |
| `DB_MIGRATION_USER` | `neondb_owner` | Flyway DDL owner |
| `DB_MIGRATION_PASSWORD` | `<NEONDB_OWNER_PASSWORD>` | Owner password from Neon Console |
| `DB_APP_USER` | `kule_app_rw` | Shared runtime Read-Write role |
| `DB_APP_PASSWORD` | `<STRONG_KULE_APP_RW_PASSWORD>` | Password set in Step 1 |
| `DB_AUTH_APP_USER` / `DB_AUTH_APP_PASSWORD` | `kule_app_rw` / `<RW_PW>` | Auth service runtime override *(optional; falls back to `DB_APP_*`)* |
| `DB_TRACKER_APP_USER` / `DB_TRACKER_APP_PASSWORD` | `kule_app_rw` / `<RW_PW>` | Tracker service runtime override *(optional; falls back to `DB_APP_*`)* |
| `DB_RO_USER` | `kule_app_ro` | Read-Only reporting/support role |
| `DB_RO_PASSWORD` | `<STRONG_KULE_APP_RO_PASSWORD>` | Password set in Step 1 |

---

## 5. Step 3 — Verify Service Accounts & WORM Audit Grants

Confirm both roles can authenticate and that `kule_app_rw` cannot mutate immutable audit tables (while `kule_app_ro` is strictly `SELECT`-only):

```powershell
# 1. Verify kule_app_rw login and effective privileges on auth.access_audit_log
docker run --rm -e PGPASSWORD="$RW_PW" postgres:16-alpine `
  psql "host=$NEON_HOST dbname=neondb user=kule_app_rw sslmode=require" `
  -c "SELECT current_user, current_database();" `
  -c "SELECT table_schema, table_name, privilege_type FROM information_schema.role_table_grants WHERE grantee = 'kule_app_rw' AND table_name IN ('access_audit_log', 'audit_event', 'audit_checkpoint') ORDER BY 1,2,3;"

# 2. Verify kule_app_ro login (should show SELECT only)
docker run --rm -e PGPASSWORD="$RO_PW" postgres:16-alpine `
  psql "host=$NEON_HOST dbname=neondb user=kule_app_ro sslmode=require" `
  -c "SELECT current_user, count(DISTINCT privilege_type) AS priv_types, string_agg(DISTINCT privilege_type, ', ') AS privs FROM information_schema.role_table_grants WHERE grantee = 'kule_app_ro';"
```

Expected:
- `kule_app_rw` on `access_audit_log`, `audit_event`, `audit_checkpoint`: **`INSERT`, `SELECT` only** (no `UPDATE`, `DELETE`, or `TRUNCATE`).
- `kule_app_ro`: **`SELECT` only**.
- Every subsequent Flyway run automatically re-applies these exact grants via `R__grant_role_permissions.sql` in `auth-service` and `tracker-service`.

---

## 6. Step 4 — Start Wave 1 Locally

Once `.env` is populated and service accounts are bootstrapped:

```powershell
# Windows PowerShell
.\deploy-local.ps1
.\deploy-local.ps1 -Status
```

```bash
# macOS / Linux
./deploy-local.sh
```

---

## 7. Password Rotation

`scripts/db/bootstrap-service-accounts.sql` is idempotent — if `kule_app_rw` or `kule_app_ro` already exists, re-running it executes `ALTER ROLE ... WITH LOGIN PASSWORD ...` and refreshes grants without dropping objects or interrupting schema ownership.

1. Re-run Step 1 with the new `rw_password` and/or `ro_password`.
2. Update `.env` (Dev) or GCP Secret Manager (Test/Prod) with the new password(s).
3. Restart the containers (`.\deploy-local.ps1`) or deploy a new Cloud Run revision to pick up the rotated secret.
