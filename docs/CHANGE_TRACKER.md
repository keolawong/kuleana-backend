# Change Tracker

**Branch:** `feat/unified-org-access-control` (`kuleana-backend` + `kuleana-frontend`)  
**Updated:** 2026-12-31

---

## Completed

### Committed & Pushed
- **`kuleana-backend` (`8c552a2`)**
  - Wired `SPRING_FLYWAY_PLACEHOLDERS_DB_APP_USER` in `docker-compose.yml` for per-service DB roles.
  - Applied `chmod +x` to `gradlew` and `deploy-local.sh`.
  - Guarded legacy `tracker-service` Flyway migrations (`V15`, `V17`–`V20`, `V28`) with idempotent checks.
  - Restored `GET /api/auth/registration-config` and `POST /api/auth/register` on V6 schema (no auto-admin grants); added `permitAll()` entry in `BaseSecurityConfig.java` and updated `AuthServiceV2Test.java`.
- **`kuleana-frontend` (`b5b10bd`)**
  - Added `VITE_BASE_PATH` (`/access/`, `/tracker/`) in `Dockerfile.admin` / `Dockerfile.tracker` and Nginx sub-path asset rewrites for direct ports (`:3000`, `:3001`).
  - Preserved query strings (`$is_args$args`) on gateway `301` redirects.
  - Fixed cross-app SSO in `packages/auth/src/AuthContext.jsx` (`/api/auth/refresh` fallback + storing `accessToken`), `SsoProtectedRoute.jsx` (same-origin `/access`), and `returnUrl.js` (allowlisted `:8080` and `:3004`).
- **`kuleana-backend` (`65bb4e7`)**
  - Migrated `assets-service` (10 controllers, `AssetTenantUtil`, `SecurityConfig`, `application.yaml`), `intake-service` (2 controllers, `IntakeTenantUtil`, `SecurityConfig`, `application.yml`), and `ringside-service` (12 controllers, `TournamentTenantUtil`, `SecurityConfig`, `application.yml`) to `OrgContextHolder`, RS256 JWKS (`AUTH_JWKS_URI`), and `TenantContextFilter`.
  - Fixed `ASSETS_BASE_URL` default (`8082` → `8083`) in `intake-service` and `.env.example`.
  - Added `R__grant_role_permissions.sql` for `asset`, `registration`, and `tournament` schemas.
  - Added `V7__enable_wave2_plus_sub_apps.sql` and applied live to Neon Dev (released `assets`, `intake`, `ringside` and enabled them for `balloon-fiesta` and `default-org`).
  - Unshelved all Wave 2–4 services and UIs in `docker-compose.yml`; all 11 containers healthy and passing `200 OK` smoke checks.
  - Updated `README.md`, `.env.example`, `docs/runbooks/tracker-deploy.md`, and `docs/runbooks/ringside-deploy.md`.
- **`kuleana-frontend` (`78f45e6`)**
  - Added `VITE_BASE_PATH` (`/assets/`, `/intake/`, `/ringside/`) and Nginx sub-path asset rewrites for `:3002`–`:3004`.
  - Fixed duplicate `proxy_read_timeout` in `docker/nginx-assets.conf`.
  - Added `/assets/`, `/intake/`, `/ringside/`, `/api/*`, and SSE proxy routes to `docker/nginx-gateway.conf`.
  - Updated `apps/kule-assets` (`App.jsx`, `AuthContext.jsx`, `ProtectedRoute.jsx`) for basename routing, `/api/auth/refresh` fallback, V6 `accessibleApps` / `appTiers` / `isSuperAdmin`, and redirected `/landing-zone` → `/`.
  - Added `basename` to `BrowserRouter` in `apps/intake/src/main.jsx` and `apps/ringside/src/main.jsx`.
  - Added `tesseract.js: false` under `allowBuilds` in `pnpm-workspace.yaml`.
  - Updated `README.md`.
- **Tracker Event Policy (`v1.0.0`) Rollout**
  - **Backend (`kuleana-backend`, `5d5f188`–`894dd50` + `V31`–`V33`):**
    - **`tracker-service` (`5d5f188`, `3c66e4f`, `V31`–`V33`):** Added `InternalIngestController` (`/api/internal/ingest/events`, `/events/bulk`, `/audit`) and `POST /api/v2/ingest/audit`, upsert-by-`externalId` + parent linking (`parentProcessDefCode` + `parentExternalId`) in `BatchIngestService`, `PiiRedactor` expansion + HMAC-SHA256 `AUDIT_IP_HMAC_KEY`, and Flyway `V29` (idempotent `audit_event.entity_id` `VARCHAR(160)` alignment + 9 global `PUBLISHED` seeds), `V30` (`OPERATION_LIFECYCLE` and `TOURNAMENT_LIFECYCLE` root seeds), `V31` (`PROFILE_UPDATED` step on `USER_LIFECYCLE` + `PASSWORD_RESET_LIFECYCLE` child), `V32` (`FORM_LIFECYCLE` root + `REGISTRATION_LIFECYCLE` `DRAFT_SAVED` step), and `V33` (`ORGANIZATION_LIFECYCLE` root + `USER_ACCESS_LIFECYCLE` child) — completing all **15** canonical lifecycles.
    - **Option A Audit Linking:** Matched user/login/security audit events (`USER_LOGIN_SUCCEEDED`, matched `USER_LOGIN_FAILED`, `ACCOUNT_LOCKED`/`ACCOUNT_UNLOCKED`, `TOKEN_REUSE_REVOCATION` with `userId != null`) link to `USER_LIFECYCLE` via `(processDefCode, externalId)` → `process_id` / `root_process_id`, while unmatched login attempts (`userId == null`) remain unlinked.
    - **Infra (`ee8162e`):** Wired `TRACKER_BASE_URL` across all 4 emitting services and `AUDIT_IP_HMAC_KEY` for `tracker-service` in `docker-compose.yml` and `.env.example`.
    - **`auth-service` (`5305c24`):** Emits zero-PII `ORGANIZATION_LIFECYCLE` → `USER_ACCESS_LIFECYCLE`, `USER_LIFECYCLE` (incl. `PROFILE_UPDATED`) → `PASSWORD_RESET_LIFECYCLE` hops, and linked login/security audit-only events via `AuthTrackerEmitter`.
    - **`intake-service` (`500a340`):** Emits `FORM_LIFECYCLE` → `REGISTRATION_LIFECYCLE` (starting at `DRAFT_SAVED`, with `esignSha256` on submit and post-submit edits) and form/pricing audit-only events; retired local `registration_tracking_events` writes.
    - **`assets-service` (`84982bb`, `fd4a30d`):** Emits `OPERATION_LIFECYCLE` root hops, `ASSET_LIFECYCLE`/`ASSET_ACTION` (bulk-aware), `CREDIT_REPORT_LIFECYCLE`, `DEVICE_LIFECYCLE`, and ops/batch audit rollups; retired local fallback timeline synthesis in `AssetHistoryStreamingService`.
    - **`ringside-service` (`858154b`, `12abe25`):** Emits nested `TOURNAMENT_LIFECYCLE` → `DIVISION_LIFECYCLE` → `BRACKET_LIFECYCLE` → `MATCH_LIFECYCLE` milestone rollups and setup/rule-override audit events while keeping `tournament.score_events` local.
  - **Frontend (`kuleana-frontend`, `1cd680a`, `ffa9b62`):** Updated `apps/kule-tracker` with labels, filters, tree badges, and login/policy audit action labels/filters for all **15** global lifecycles and policy audit actions.
- **Neon Dev**
  - Configured `.env` secrets (`JWT_SECRET`, `INTERNAL_TASK_API_KEY`, `INTERNAL_SERVICE_KEY`) and per-app DB credentials.
  - Registered `keolawong` and promoted to `KULE_SUPER_ADMIN` + `org-admins` (`balloon-fiesta`, `default-org`).

---

## Open Tasks

- [ ] QA AppSwitcher, OrgSwitcher, and core flows across `/access/`, `/tracker/`, `/assets/`, `/intake/`, and `/ringside/` as super admin and as a non-admin user.
- [x] Commit and push uncommitted changes in both repos via `/cap` (stay on `feat/unified-org-access-control`). *(Backend `65bb4e7`, Frontend `78f45e6`)*
- [x] Restart `auth-service` once so Flyway records `V7__enable_wave2_plus_sub_apps.sql` in `auth.flyway_schema_history`. *(Verified on Neon Dev: `Successfully applied 1 migration to schema "auth", now at version v7`)*
- [x] Migrate `apps/kule-assets` from legacy `ProtectedRoute.jsx` / `PAGE_/...` roles to shared `@kule/auth` `AppGuard` and `KuleAppShell`. *(Uncommitted on `feat/unified-org-access-control`; bundled `bootstrap-icons` locally for CSP-safe icons, fixed `KuleAppShell` sidebar/main independent scrolling, Admin tab overflow/borders, Bootstrap heading scale & dark-mode badge contrast, `BASE_URL`-prefixed print popups, `ShiftReview` height, and re-wired `/landing-zone` to `LandingZone`)*
- [x] Wrap `apps/intake` and `apps/ringside` protected routes with `AppGuard` and adopt `KuleAppShell`. *(Uncommitted on `feat/unified-org-access-control`; added `ThemeProvider`, `ErrorBoundary`, and fixed `intake` `OrgSwitcher` prop mismatch)*
- [x] Run full test suites for `assets-service`, `intake-service`, and `ringside-service` (update stale `TenantSecurityUtil` comment in `RegistrationIntegrationTest.java`). *(All 5 modules green on JDK 25: `security-starter` 25/25, `auth` 23/23, `ringside` 67/67, `intake` 67/67, `assets` 244/244; fixed `/api/internal/**` header/interceptor mismatch and added `@RequiresAccess` annotations across Wave 2–3 controllers)*
- [ ] For Test/Prod: provision GCP Secret Manager secrets (`DB_*`, `AUTH_JWT_PRIVATE_KEY_PEM`, `AUTH_JWT_PUBLIC_KEY_PEM`, `AUTH_JWT_KEY_ID`, `INTERNAL_TASK_API_KEY`, `DB_SEALER_*`), run `flyway repair` once on pre-existing DBs (`tracker` `V15`–`V20`/`V28`), and verify `V7`. *(Pre-flight code/docs prep done: `R__grant_role_permissions.sql` shared-role guard, `AUTH_JWT_*` naming alignment, `bootstrap-service-accounts.sql`, prod revocation fail-closed, Compose fail-fast secrets)*
- [x] Clean up minor gateway console warnings (`/vite.svg`, `/favicon.ico` 404s; inline theme script CSP warning). *(Inline SVG favicon, `204` `/favicon.ico` route, external `public/theme-init.js` across all 5 apps, replaced CDN `bootstrap-icons` with locally bundled `bootstrap-icons`)*
- [ ] Commit and push the latest uncommitted fixes in both repos on `feat/unified-org-access-control` (after frontend `pnpm` build/test and local QA).
