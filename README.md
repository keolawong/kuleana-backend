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

Shared libraries: `shared/security-starter` (RS256 JWKS verification, `TenantContextFilter`, `OrgContextHolder`, `InternalServiceAuthFilter`).

## Build & Test

Run from the repository root with Gradle wrapper (requires JDK 25 locally, or via Docker):

```bash
# macOS / Linux (local JDK 25)
./gradlew :services:auth-service:test :services:auth-service:bootJar --no-daemon
./gradlew :services:tracker-service:clean :services:tracker-service:bootJar -x test --no-daemon
./gradlew :services:assets-service:bootJar -x test --no-daemon
./gradlew :services:intake-service:bootJar -x test --no-daemon
./gradlew :services:ringside-service:bootJar -x test --no-daemon

# Docker fallback (when JDK 25 is not installed locally)
docker run --rm -v "$PWD":/workspace -v kuleana-gradle-cache:/root/.gradle -w /workspace \
  eclipse-temurin:25-jdk ./gradlew :services:assets-service:bootJar -x test --no-daemon
```

```powershell
# Windows PowerShell
.\gradlew.bat :services:tracker-service:test --no-daemon
.\gradlew.bat :services:ringside-service:test --no-daemon
.\gradlew.bat :services:tracker-service:clean :services:tracker-service:bootJar -x test --no-daemon
.\gradlew.bat :services:ringside-service:clean :services:ringside-service:bootJar -x test --no-daemon
```

## Local Docker Deployment

See `.env.example` and `deploy-local.sh` / `deploy-local.ps1`:

```bash
# macOS / Linux
chmod +x ./gradlew ./deploy-local.sh
docker compose up -d --build
# Or rebuild after pre-building JARs via Docker:
./deploy-local.sh --no-build
```

```powershell
# Windows PowerShell
.\deploy-local.ps1            # Build JARs and run docker compose up -d --build
.\deploy-local.ps1 -Status    # Check container and /actuator/health endpoints
.\deploy-local.ps1 -Logs      # Stream logs
.\deploy-local.ps1 -Down      # Stop containers
```

### Auth & Environment Notes
- All downstream services (`tracker`, `assets`, `intake`, `ringside`) verify RS256 access tokens via **`AUTH_JWKS_URI`** (defaults to `http://auth-service:8081/.well-known/jwks.json` in Docker Compose).
- Local `.env` supports per-service DB runtime overrides (`DB_AUTH_APP_*`, `DB_TRACKER_APP_*`, `DB_ASSET_APP_*`, `DB_INTAKE_APP_*`, `DB_RINGSIDE_APP_*`), passed to Flyway via `SPRING_FLYWAY_PLACEHOLDERS_DB_APP_USER`.
- `tracker-service` in `prod` also requires `DB_SEALER_URL` / `DB_SEALER_USER` / `DB_SEALER_PASSWORD` and `INTERNAL_TASK_API_KEY`.
- Include `http://localhost:8080` and `http://localhost:3000`–`3004` in `CORS_ALLOWED_ORIGINS`.

## Service Docs, Runbooks & Logs

- [Change Tracker](docs/CHANGE_TRACKER.md) — Completed changes (committed & uncommitted) and open tasks.
- [Database Credentials & Service Account Setup](scripts/db/README.md) — Neon Dev/Test/Prod endpoints, bootstrapping runtime & read-only accounts, `.env` configuration, verification, and password rotation.
- [Tracker Service README](services/tracker-service/README.md) — v2 hierarchical `ltree` processes, DAG/linear hops, tamper-evident SHA-256 audit ledger, controls, Four-Eyes/SoD, RBAC, batch ingestion, SSE, and v1 `/api/tracking/status` shim.
- [Tracker Deploy & Audit Incident Runbook](docs/runbooks/tracker-deploy.md) — Neon `tracker_app` vs `tracker_audit_sealer` roles, required secrets, Flyway `V22`–`V28` (and idempotent guard notes), partition management, `DEAD_LETTER` triage, and tamper response.
- [Ringside Service README](services/ringside-service/README.md) — EventRules v2, `ATTEMPT_RATIO` (Board Breaking) & Pre-Break Declarations (`V8`), inheritance/locking, state reducer, progression engines, and API endpoints.
- [Ringside Docker Deploy & Troubleshooting Runbook](docs/runbooks/ringside-deploy.md) — Targeted container rebuilds, stale JAR cleanup, `AUTH_JWKS_URI`, `INTERNAL_TASK_API_KEY`, and Flyway `v8` verification.
