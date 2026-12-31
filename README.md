# Kuleana Backend

Multi-service Java 25 / Spring Boot 4 backend monorepo for Kuleana Systems. All **Waves 1–4** are active behind the single-origin Nginx gateway (`:8080`).

## Services & Ports

| Module | Service Port | Schema | UI Partner (Direct Port) | Gateway URL |
| :--- | :---: | :--- | :--- | :--- |
| `services/auth-service` | `8081` | `auth` | `kule-admin` (`:3000`) | `http://localhost:8080/access/` |
| `services/tracker-service` | `8082` | `tracker` | `kule-tracker` (`:3001`) | `http://localhost:8080/tracker/` |
| `services/assets-service` | `8083` | `asset` | `kule-assets` (`:3002`) | `http://localhost:8080/assets/` |
| `services/intake-service` | `8084` | `registration` | `intake` (`:3003`) | `http://localhost:8080/intake/` |
| `services/ringside-service` | `8085` | `tournament` | `ringside` (`:3004`) | `http://localhost:8080/ringside/` |
| `gateway` (Nginx) | `8080` | — | Single-origin entry point for cookies/SSO | `http://localhost:8080/` |

Shared libraries: `shared/security-starter` (RS256 JWKS verification, `TenantContextFilter`, `OrgContextHolder`, fail-closed `@RequiresAccess` interceptor, `InternalServiceAuthFilter`).

## Build & Test

Run from the repository root with Gradle wrapper (requires JDK 25 locally; container runtime uses `-XX:+UseZGC` only):

```bash
# macOS / Linux (run tests for all 5 services + shared security-starter)
./gradlew :shared:security-starter:test \
  :services:auth-service:test \
  :services:tracker-service:test \
  :services:assets-service:test \
  :services:intake-service:test \
  :services:ringside-service:test \
  --no-daemon

# Clean build executable JARs
./gradlew :services:auth-service:clean :services:auth-service:bootJar -x test --no-daemon
./gradlew :services:tracker-service:clean :services:tracker-service:bootJar -x test --no-daemon
./gradlew :services:assets-service:clean :services:assets-service:bootJar -x test --no-daemon
./gradlew :services:intake-service:clean :services:intake-service:bootJar -x test --no-daemon
./gradlew :services:ringside-service:clean :services:ringside-service:bootJar -x test --no-daemon

# Docker fallback (when JDK 25 is not installed locally)
docker run --rm -v "$PWD":/workspace -v kuleana-gradle-cache:/root/.gradle -w /workspace \
  eclipse-temurin:25-jdk ./gradlew :services:assets-service:bootJar -x test --no-daemon
```

```powershell
# Windows PowerShell (run tests for all 5 services + shared security-starter)
.\gradlew.bat :shared:security-starter:test :services:auth-service:test :services:tracker-service:test :services:assets-service:test :services:intake-service:test :services:ringside-service:test --no-daemon
.\gradlew.bat :services:tracker-service:clean :services:tracker-service:bootJar -x test --no-daemon
.\gradlew.bat :services:ringside-service:clean :services:ringside-service:bootJar -x test --no-daemon
```

## Local Docker Deployment

`deploy-local.sh` starts all **11 containers** by default (5 backends bound to `127.0.0.1:8081–8085`, 5 UIs on `:3000–3004`, and the Nginx gateway on `:8080`; no `--include-shelved` flag needed). Pass `--local-db` only to add optional local PostgreSQL. See `.env.example` and `deploy-local.sh` / `deploy-local.ps1`:

```bash
# macOS / Linux
chmod +x ./gradlew ./deploy-local.sh
./deploy-local.sh
# Or skip Gradle build when JARs are pre-built:
./deploy-local.sh --no-build
# Lifecycle helpers:
./deploy-local.sh status   # Containers, /actuator/health, gateway & UI checks
./deploy-local.sh logs
./deploy-local.sh down
```

```powershell
# Windows PowerShell
.\deploy-local.ps1            # Build JARs and run docker compose up -d --build
.\deploy-local.ps1 -Status    # Check container and /actuator/health endpoints
.\deploy-local.ps1 -Logs      # Stream logs
.\deploy-local.ps1 -Down      # Stop containers
```

### Auth, Security & Environment Notes
- **Fail-fast `.env` secrets:** `docker-compose.yml` enforces required variables (`DB_HOST`, `DB_NAME`, `DB_MIGRATION_*`, `DB_APP_*` or per-service `DB_*_APP_*`, `JWT_SECRET`, `INTERNAL_TASK_API_KEY`, `INTERNAL_SERVICE_KEY`) and fails immediately if unset.
- **Tracker Event Policy:** `TRACKER_BASE_URL` (default `http://tracker-service:8082`) is wired across `auth-service`, `assets-service`, `intake-service`, and `ringside-service` for zero-PII internal event/audit ingestion (`POST /api/internal/ingest/{events,events/bulk,audit}`) spanning **15 global `PUBLISHED` lifecycles** (`V29`–`V33`) across all 5 services (`auth-service`, `tracker-service`, `intake-service`, `assets-service`, `ringside-service`). `tracker-service` uses **`AUDIT_IP_HMAC_KEY`** (min 32 random bytes in Test/Prod) for HMAC-SHA256 IP address hashing in `PiiRedactor`.
- **RS256 signing & JWKS:** `auth-service` (`V1`–`V7`) uses **`AUTH_JWT_PRIVATE_KEY_PEM`**, **`AUTH_JWT_PUBLIC_KEY_PEM`**, and **`AUTH_JWT_KEY_ID`** (required outside local/test profiles). All downstream services verify RS256 access tokens via **`AUTH_JWKS_URI`** (defaults to `http://auth-service:8081/.well-known/jwks.json` in Docker Compose).
- **Authorization & revocation:** All 5 services enforce fail-closed `@RequiresAccess` + `OrgContextHolder`. Downstream `application-prod` configs set **`security.revocation.allow-noop: false`**.
- **Internal APIs:** `/api/internal/**` is authenticated by `InternalServiceAuthFilter` (`ROLE_SERVICE`) accepting `X-Internal-Service-Key` (plus backwards-compatible `X-Internal-Task-Key` and `X-Internal-Api-Key`), constant-time checked with a **16-character minimum key length**.
- **DB & Flyway:** Local `.env` supports per-service DB runtime overrides (`DB_AUTH_APP_*`, `DB_TRACKER_APP_*`, `DB_ASSET_APP_*`, `DB_INTAKE_APP_*`, `DB_RINGSIDE_APP_*`), passed to Flyway via `SPRING_FLYWAY_PLACEHOLDERS_DB_APP_USER`. `tracker-service` in `prod` also requires `DB_SEALER_URL` / `DB_SEALER_USER` / `DB_SEALER_PASSWORD`.
- **Probes & ports:** Backend ports `8081`–`8085` bind to `127.0.0.1` only. Readiness/liveness probes live at `/actuator/health/readiness` and `/actuator/health/liveness` (used by `docker/Dockerfile.service` and `intake`/`ringside` compose healthchecks; `auth`/`tracker`/`assets` check `/actuator/health`).
- **CORS:** Include `http://localhost:8080` and `http://localhost:3000`–`3004` in `CORS_ALLOWED_ORIGINS`.

## Service Docs, Runbooks & Logs

- [Change Tracker](docs/CHANGE_TRACKER.md) — Completed changes (committed & uncommitted) and open tasks.
- [Database Credentials & Service Account Setup](scripts/db/README.md) — Neon Dev/Test/Prod endpoints, bootstrapping runtime & read-only accounts, `.env` configuration, verification, and password rotation.
- [Tracker Service README](services/tracker-service/README.md) — v2 hierarchical `ltree` processes, DAG/linear hops, tamper-evident SHA-256 audit ledger, controls, Four-Eyes/SoD, RBAC, batch ingestion, SSE, and v1 `/api/tracking/status` shim.
- [Tracker Deploy & Audit Incident Runbook](docs/runbooks/tracker-deploy.md) — Neon `tracker_app` vs `tracker_audit_sealer` roles, required secrets (`AUDIT_IP_HMAC_KEY`, `TRACKER_BASE_URL`), Flyway `V22`–`V33` (and idempotent guard notes), partition management, `DEAD_LETTER` triage, and tamper response.
- [Ringside Service README](services/ringside-service/README.md) — EventRules v2, `ATTEMPT_RATIO` (Board Breaking) & Pre-Break Declarations (`V8`), inheritance/locking, state reducer, progression engines, and API endpoints.
- [Ringside Docker Deploy & Troubleshooting Runbook](docs/runbooks/ringside-deploy.md) — Targeted container rebuilds, stale JAR cleanup, `AUTH_JWKS_URI`, `INTERNAL_TASK_API_KEY`, and Flyway `v8` verification.
