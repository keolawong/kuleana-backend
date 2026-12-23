# Kuleana Backend

Multi-service Java 25 / Spring Boot 4 backend monorepo for Kuleana Systems.

## Services

| Module | Port | Schema | UI Partner |
| :--- | :---: | :--- | :--- |
| `services/auth-service` | `8081` | `auth` | `kule-admin` (`3000`) |
| `services/assets-service` | `8082` | `asset` | `kule-assets` (`3001`) |
| `services/tracker-service` | `8083` | `tracker` | `kule-tracker` (`3002`), `kule-assets` (`3001`, v1 shim) |
| `services/intake-service` | `8084` | `registration` | `intake` (`3003`) |
| `services/ringside-service` | `8085` | `tournament` | `ringside` (`3004`) |

Shared libraries: `shared/security-starter`.

## Build & Test

Run from the repository root with Gradle wrapper:

```powershell
# Run tracker-service tests (RBAC/SoD, hash-chain tamper detection, transitions, cursor pagination, v1 compat)
.\gradlew.bat :services:tracker-service:test --no-daemon

# Run ringside-service tests (includes EffectiveRulesResolver, MatchStateReducer, and ProgressionEngineMatrixTest)
.\gradlew.bat :services:ringside-service:test --no-daemon

# Clean build of tracker-service or ringside-service executable JAR (avoids stale JARs in build/libs/)
.\gradlew.bat :services:tracker-service:clean :services:tracker-service:bootJar -x test --no-daemon
.\gradlew.bat :services:ringside-service:clean :services:ringside-service:bootJar -x test --no-daemon
```

## Local Docker Deployment

See `.env.example` and `deploy-local.ps1` / `deploy-local.sh`:

```powershell
.\deploy-local.ps1            # Build all 5 JARs and run docker compose up -d --build
.\deploy-local.ps1 -Status    # Check container and /actuator/health endpoints
.\deploy-local.ps1 -Logs      # Stream logs
.\deploy-local.ps1 -Down      # Stop containers
```

Required tracker env vars (in addition to `.env.example` base keys): `DB_TRACKER_APP_USER` / `DB_TRACKER_APP_PASSWORD`, `INTERNAL_TASK_API_KEY`, and (required in `prod`) `DB_SEALER_URL` / `DB_SEALER_USER` / `DB_SEALER_PASSWORD`. Include `http://localhost:3002` in `CORS_ALLOWED_ORIGINS`.

## Service Docs & Runbooks

- [Database Credentials & Service Account Setup](scripts/db/README.md) — Neon Dev/Test/Prod endpoints, bootstrapping `kule_app_rw` (WORM-enforced) and `kule_app_ro` via `bootstrap-service-accounts.sql`, `.env` configuration, verification, and password rotation.
- [Tracker Service README](services/tracker-service/README.md) — v2 hierarchical `ltree` processes, DAG/linear hops, tamper-evident SHA-256 audit ledger, preventative/detective controls, Four-Eyes/SoD, RBAC, batch ingestion, SSE, and v1 `/api/tracking/status` shim.
- [Tracker Deploy & Audit Incident Runbook](docs/runbooks/tracker-deploy.md) — Neon `tracker_app` vs `tracker_audit_sealer` roles, required secrets (`DB_TRACKER_APP_*`, `DB_SEALER_*`, `INTERNAL_TASK_API_KEY`), Flyway `V22`–`V26`, partition management, `DEAD_LETTER` triage, and tamper response.
- [Ringside Service README](services/ringside-service/README.md) — EventRules v2, `ATTEMPT_RATIO` (Board Breaking) & Pre-Break Declarations (`V8`), inheritance/locking, state reducer, progression engines, and API endpoints.
- [Ringside Docker Deploy & Troubleshooting Runbook](docs/runbooks/ringside-deploy.md) — Targeted container rebuilds, stale JAR cleanup, `INTERNAL_TASK_API_KEY`, and Flyway `v8` verification.
