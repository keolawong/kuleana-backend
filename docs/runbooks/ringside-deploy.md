# Runbook: Ringside Docker Deploy & Troubleshooting

Applies to `kuleana-ringside-service` (`:8085`) and `kuleana-ringside-ui` (`:3004`, gateway `http://localhost:8080/ringside/`) on Docker network `kuleana-backend_kuleana-net`.

## 1. Clean Build (Prevent Stale JARs)

`docker/Dockerfile.service` selects a JAR using `find /tmp/libs -name "${SERVICE_NAME}-*.jar" ! -name "*-plain.jar" | head -n 1`.
If an older versioned JAR (e.g., `1.0.0-SNAPSHOT.jar`) remains in `services/ringside-service/build/libs/` alongside `1.1.0-SNAPSHOT.jar`, Docker can silently package the stale JAR without newer Flyway migrations.

Always run `clean` before `bootJar` (or remove old JARs first):

```powershell
Set-Location h:\git\kuleana-backend
.\gradlew.bat :services:ringside-service:clean :services:ringside-service:bootJar -x test --no-daemon
```

Verify `V6__ringside_board_config_v2.sql` and `V8__attempt_ratio_declarations_lock.sql` are inside the built JAR:

```powershell
jar tf services\ringside-service\build\libs\ringside-service-1.1.0-SNAPSHOT.jar | Select-String "migration"
```

## 2. Build & Redeploy `ringside-service`

```powershell
docker build -f docker/Dockerfile.service `
  --build-arg SERVICE_NAME=ringside-service `
  --build-arg SERVICE_PORT=8085 `
  -t kuleana-backend-ringside-service:latest .
```

Ensure required environment variables are set (never commit real secrets; `docker-compose.yml` fails fast if omitted):
- `DB_HOST`, `DB_NAME`, `DB_SSLMODE`, `DB_MIGRATION_USER`, `DB_MIGRATION_PASSWORD`
- `DB_RINGSIDE_APP_USER` / `DB_RINGSIDE_APP_PASSWORD` (for `docker-compose.yml`, passed to Flyway via `SPRING_FLYWAY_PLACEHOLDERS_DB_APP_USER`) or `DB_APP_USER` / `DB_APP_PASSWORD`
- `AUTH_JWKS_URI` (defaults to `http://auth-service:8081/.well-known/jwks.json`; RS256 JWKS verification + `@RequiresAccess` + `OrgContextHolder` via `shared:security-starter`)
- `security.revocation.allow-noop: false` is enforced in `application-prod.yml`
- **`JWT_SECRET`**, **`INTERNAL_TASK_API_KEY`**, and **`INTERNAL_SERVICE_KEY`** (mandatory fail-fast; internal keys min 16 chars, `/api/internal/**` accepts `X-Internal-Service-Key`, `X-Internal-Task-Key`, or `X-Internal-Api-Key`)

With a complete `.env`:

```powershell
docker compose up -d --no-deps --build ringside-service
```

## 3. Verify Flyway `v8`, Health & UI Proxy

```powershell
# 1. Confirm Flyway migrated tournament schema to v8
docker logs kuleana-ringside-service --tail 80 | Select-String "Flyway|DbMigrate|version"
# Expected: Successfully applied ... now at version v8 (or up to date at v8)

# 2. Backend readiness/liveness (bound to 127.0.0.1:8085 in Docker Compose)
Invoke-RestMethod -Uri "http://127.0.0.1:8085/actuator/health/readiness" -TimeoutSec 5
Invoke-RestMethod -Uri "http://127.0.0.1:8085/actuator/health/liveness" -TimeoutSec 5
# Expected: {"status":"UP"}

# 3. Frontend UI (gateway & direct) and reverse proxy
curl -s -o /dev/null -w "gateway /ringside/ -> %{http_code}\n" http://localhost:8080/ringside/
curl -s -o /dev/null -w "direct :3004/      -> %{http_code}\n" http://localhost:3004/
curl -s -o /dev/null -w "public API         -> %{http_code}\n" http://localhost:8080/api/public/tournaments
```

## 4. Known Troubleshooting Issues

| Symptom | Cause | Fix |
| :--- | :--- | :--- |
| Flyway logs `Current version of schema "tournament": 4` / `No migration necessary` | Stale `1.0.0-SNAPSHOT.jar` in `build/libs/` was picked up by `Dockerfile.service` | Run `:services:ringside-service:clean :services:ringside-service:bootJar`, verify `V6` via `jar tf`, rebuild image |
| Backend restart loop: `Could not resolve placeholder 'INTERNAL_TASK_API_KEY'` | Legacy container env / `.env` is missing `INTERNAL_TASK_API_KEY` | Generate a 32-byte CSPRNG hex key, add to `.env`, and recreate container |
| `docker compose` interpolation errors for `DB_*_APP_USER` | Local `.env` predates per-service DB user vars in `docker-compose.yml` | Populate missing keys from `.env.example` |
| `kuleana-ringside-ui` fails with `duplicate "proxy_read_timeout"` | Frontend `nginx-ringside.conf` and `proxy_params.conf` both define `proxy_read_timeout` | Remove the duplicate directive in `kuleana-frontend/docker/` and verify with `nginx -t` |
| `nginx: open() "/tmp/nginx.pid" failed (13: Permission denied)` | Running `nginx -t` as `root` in `nginx-unprivileged` leaves a root-owned `/tmp/nginx.pid` | Append `rm -f /tmp/nginx.pid` after `nginx -t` in the Dockerfile `RUN` step |
