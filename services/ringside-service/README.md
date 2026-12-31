# Ringside Service (`services/ringside-service`)

Spring Boot 4 / Java 25 tournament runner, scoring ledger, and bracket progression API (port `8085`, PostgreSQL schema `tournament`).

## Ringside Board Config v2

### Database Migrations (`V6`–`V8`, schema at `v8`)
- **`V6__ringside_board_config_v2.sql`:**
  - `tournament.divisions`: added `rule_overrides_json JSONB`.
  - `tournament.division_runs`: added `rule_overrides_json JSONB`, `locked_rules_json JSONB`, `rules_locked_at_utc TIMESTAMPTZ`.
  - `tournament.matches_or_heats`: added `bracket_section VARCHAR(32)`.
  - `tournament.bracket_audit_log`: added `reason_code VARCHAR(64)`.
- **`V7__create_division_assignments.sql`:** added division assignment schema.
- **`V8__attempt_ratio_declarations_lock.sql`:**
  - `tournament.division_runs`: added `declarations_locked BOOLEAN NOT NULL DEFAULT FALSE`, `declarations_locked_at_utc TIMESTAMPTZ`.

### Hierarchical Inheritance & Rule Locking (`EffectiveRulesResolver`)
- **Resolution order:** `deepMerge(normalizeToV2(EventConfig.rulesJson), Division.ruleOverridesJson, DivisionRun.ruleOverridesJson)`.
- **Backward compatibility:** Existing `EventConfig.rules_json` payloads with `schemaVersion: 1`, `null`, or legacy fields (`type`, `rounds`, `roundDurationSec`, `pointGapCap`, `maxWarnings`, etc.) auto-normalize transparently to `schemaVersion: 2`.
- **Rule locking:** Starting a division freezes the resolved rules into `division_runs.locked_rules_json` with `rules_locked_at_utc`. Subsequent `EventConfig` edits do not mutate in-progress or completed divisions.
- **Emergency override (`ADMIN_ONLY`):** `POST /api/tournaments/{tournamentId}/divisions/{divisionRunId}/emergency-override` requires role `ADMIN`/`SUPERADMIN`/`OWNER` and a non-blank `reasonCode`, updates `locked_rules_json`, and writes immutable entries to both `bracket_audit_log` and `score_events` (broadcasting over SSE).

### Scoring Engine & State Reducer (`MatchStateReducer` & `ScoreMutationService`)
- Pure deterministic reduction over the append-only `score_events` ledger for live taps, cascaded `UNDO`, and offline `/events/batch` replays.
- **Scoring modes:** `POINTS` (`CUMULATIVE` & `BEST_OF_ROUNDS`), `SCORE_ONLY`, `TIME_ONLY` (`SHARED_CLOCK` & `SHARED_START_INDEPENDENT_STOP` + `MANUAL_TIME_ENTERED`), `PANEL_JUDGED` (`dropHighLow`), `JUDGE_DECISION` (majority flags), and **`ATTEMPT_RATIO`** (Board Breaking / Attempt & Success).
- **Custom action palettes:** Dynamic `pointActions[]` and `penaltyActions[]` (`WARNING_ONLY`, `DEDUCT_POINTS`, `AWARD_OPPONENT_POINTS`, `ADD_TIME_MS`, `DISQUALIFY`).
- **Generic penalty conversions (`penaltyConversions[]`):** `sourceCount` of `sourcePenaltyId` → `targetCount` of `targetPenaltyId` with **no double-counting** and cascaded `UNDO` (undoing a trigger event reverses its converted penalty effects).
- **3 independent DQ triggers:** per-type `maxCountBeforeDq`, non-double-counted `maxPenaltyPointsBeforeDq`, and `maxTotalPenaltiesBeforeDq`.
- **Safety & timing:** `pointGapRule` (supports `IMMEDIATE`, `END_OF_ROUND`, `AFTER_MIN_ROUND` with `minFullRounds`), `INJURY_TIMEOUT_START` / `INJURY_TIMEOUT_END` / `MEDICAL_FORFEIT`, `CLOCK_ADJUSTED`, and **Strict In-Progress Switch Lock** (returns `409 CONFLICT` when switching away from a `LIVE` / `IN_PROGRESS` match).
- **Clean undo projection:** Undoing `MANUAL_TIME_ENTERED`, `LANE_STOP`, `STOPWATCH_STOP`, `JUDGE_SCORE_SUBMITTED`, or `ATTEMPT_COMPLETED` clears stale `rawElapsedMs`, `adjustedTimeMs`, `attempts`, and `judgeScores`.

## `ATTEMPT_RATIO` Mode (Board Breaking / Attempt & Success)

- **`EventRules.AttemptRatioConfig` defaults:**
  ```json
  {
    "itemLabel": "Boards",
    "showPercentageOnBoard": true,
    "judgeVoteTieBreaker": true,
    "requirePreBreakDeclarations": true
  }
  ```
- **Win conditions (`GroupProgressionEngine.calculateAttemptRatioStandings`):**
  1. `completedCount` **DESC** (most broken/completed wins; clamped to `completedCount <= declaredCount` when `declaredCount > 0`)
  2. Exact ratio `completedCount / (double) declaredCount` **DESC** (displayed as `completionPct` rounded to 1 decimal `HALF_UP`; `0/N` yields `0.0%`)
  3. `tieBreakVotes` **DESC** (judges vote; `needsJudgeVote: true` when 2+ finalized competitors tie on all three)
- **Ledger events (all `UNDO`-reversible):**
  - `ATTEMPT_DECLARED`: `{ side?, declaredCount }`
  - `ATTEMPT_COMPLETED_UPDATED`: `{ side?, completedCount? | delta? }`
  - `TIE_BREAK_VOTE`: `{ competitorId?, votes? } | { votesByCompetitor: { [uuid]: int } }`
- **Pre-Break Declarations Lock (`409 Conflict` enforcement when `requirePreBreakDeclarations: true`):**
  - `POST /api/tournaments/{tournamentId}/divisions/{divisionRunId}/declarations` (`{ declarations: [{ competitorId, declaredCount }], lock?: boolean }`)
  - `POST /api/tournaments/{tournamentId}/divisions/{divisionRunId}/declarations/lock` (validates every active competitor has `declaredCount > 0`, persists `declarationsLocked = true`, emits `DECLARATIONS_LOCKED` SSE)
  - `POST /api/tournaments/{tournamentId}/divisions/{divisionRunId}/declarations/unlock` (operators allowed only before any `completedCount > 0`; `ADMIN_ONLY` + `reasonCode` once breaking starts; writes `BracketAuditLog` and emits `DECLARATIONS_UNLOCKED` SSE)
  - `ATTEMPT_COMPLETED_UPDATED` is rejected with `409 Conflict` while `!declarationsLocked`; `ATTEMPT_DECLARED` is rejected with `409 Conflict` once `declarationsLocked`.
  - `declarationsLocked` and `declarationsLockedAtUtc` are exposed on `GET /api/tournaments/{tId}/rings/{rId}`, both standings endpoints, `PublicRingBoardDto`, and `getPublicRingScoreboard`.

## Progression Engines (`service/progression/`)

| Engine | Key Capabilities |
| :--- | :--- |
| `GroupProgressionEngine` | `INDIVIDUAL_HEAT` (multi-attempt `BEST_ATTEMPT`/`CUMULATIVE`) and `ROUND_ROBIN`; configurable tie-breaker chains; `advanceTopK` into a Finals bracket. |
| `SingleEliminationEngine` | Power-of-2 tree, Round-1 BYE propagation, `bronzePolicy` (`SINGLE_BRONZE_PLAYOFF` via `loser_next_match_id` vs. `DUAL_BRONZE`). |
| `DoubleEliminationEngine` | Linked Winners (`WB`) & Losers (`LB`) brackets with cross-seeding, `dqDropsToLosers`, and configurable Grand Finals Reset (`GF-1` / conditional `GF-2`: staged when LB wins `GF-1`, auto-skipped when WB wins `GF-1`). |
| `BrazilianRepechageEngine` | Default `TRUE_SECOND_BRAZILIAN` (`N >= 3`), dynamic repechage slotting, 3-competitor `Comp 2 vs Comp 3` rule, `skipTrueSecondIfAlreadyMet` check, plus `WKF_FULL_PATH_DUAL_BRONZE` and `IJF_QUARTERFINAL_DUAL_BRONZE` variants. |

## API Endpoints & Key DTOs

### Event Config & Rule Overrides
- `GET /api/tournaments/{tournamentId}/event-configs`
- `POST /api/tournaments/{tournamentId}/event-configs`
- `PUT /api/tournaments/{tournamentId}/event-configs/{eventConfigId}`
- `GET /api/tournaments/{tournamentId}/divisions/{divisionRunId}/overrides` (alias: `/effective-rules`)
- `PATCH /api/tournaments/{tournamentId}/divisions/{divisionRunId}/overrides` (alias: `/rule-overrides`; body `{ ruleOverrides }`, optional `?mode=MERGE|REPLACE`)
- `POST /api/tournaments/{tournamentId}/divisions/overrides/bulk` (body `{ divisionRunIds, ruleOverrides, mode? }`)
- `POST /api/tournaments/{tournamentId}/divisions/{divisionRunId}/emergency-override` (`ADMIN_ONLY`; body `{ reasonCode, note?, ruleOverrides?, lockedRules? }`)
- `GET /api/tournaments/divisions/{divisionId}/rule-overrides`
- `PATCH /api/tournaments/divisions/{divisionId}/rule-overrides`
- `POST /api/tournaments/{tournamentId}/divisions/bulk-rule-overrides`

`EffectiveRulesResponse`:
```json
{
  "divisionId": "uuid",
  "divisionRunId": "uuid",
  "eventConfigId": "uuid",
  "locked": true,
  "rulesLockedAtUtc": "2026-12-19T00:00:00Z",
  "ruleOverrides": {},
  "lockedRules": {},
  "effectiveRules": {}
}
```

### Operator, Scoring Ledger & Bracket Progression
- `POST /api/tournaments/{tournamentId}/events/batch` — accepts `ScoreEventCommand[]`:
  ```json
  {
    "idempotencyKey": "uuid",
    "ringId": "uuid",
    "matchId": "uuid",
    "eventType": "CLOCK_ADJUSTED | MANUAL_TIME_ENTERED | INJURY_TIMEOUT_START | INJURY_TIMEOUT_END | MEDICAL_FORFEIT | SCORE_AWARDED | PENALTY_APPLIED | UNDO | ...",
    "expectedStateVersion": 0,
    "payload": {},
    "reasonCode": null
  }
  ```
- `GET /api/tournaments/{tournamentId}/matches/{matchId}/events`
- `POST /api/tournaments/{tournamentId}/rings/{ringId}/load-match/{matchId}` (`409` if another match is `LIVE`)
- `POST /api/tournaments/{tournamentId}/rings/{ringId}/load-competitor/{competitorId}` (`409` if another match is `LIVE`)
- `POST /api/tournaments/brackets/{divisionRunId}/matches/{matchId}/advance`
- `GET /api/tournaments/brackets/{divisionRunId}/standings` (alias: `GET /api/tournaments/{tournamentId}/divisions/{divisionRunId}/standings`)
- `POST /api/tournaments/brackets/{divisionRunId}/advance-top-k`
- `GET /api/tournaments/brackets/{divisionRunId}/results/podium`

### Public Read Endpoints (PII masked to `First L.`)
- `GET /api/public/tournaments/{tournamentId}/brackets/{divisionRunId}`
- `GET /api/public/tournaments/{tournamentId}/brackets/{divisionRunId}/standings` (alias: `GET /api/public/tournaments/{tournamentId}/divisions/{divisionRunId}/standings`)
- `GET /api/public/tournaments/{tournamentId}/rings/{ringId}/scoreboard`

## Security & Database Grants

- **Auth & Access Control:** Verifies RS256 JWTs via `AUTH_JWKS_URI` with `OrgContextHolder` tenant scoping and fail-closed `@RequiresAccess` authorization (`security.revocation.allow-noop: false` in `prod`).
- **Internal APIs:** `/api/internal/**` is protected by `InternalServiceAuthFilter` (`X-Internal-Service-Key`, `X-Internal-Task-Key`, or `X-Internal-Api-Key`; 16-char minimum length).
- **DB Role Guard:** `R__grant_role_permissions.sql` only revokes `auth.*` writes when `${db_app_user}` is not in `('kule_app_rw', 'kule_auth_rw')`.

## Tests

```bash
./gradlew :services:ringside-service:test --no-daemon
# Clean bootJar (Java 25 / -XX:+UseZGC in Docker)
./gradlew :services:ringside-service:clean :services:ringside-service:bootJar -x test --no-daemon
```

**67/67 tests passing across 18 test files.** Key suites:
- `AttemptRatioTest` — `6/8 > 5/5 > 5/6` ranking, `completedCount <= declaredCount` clamping, `0/6` vs `0/8` ties, `needsJudgeVote`, `TIE_BREAK_VOTE`, `UNDO` reversal, and `attemptRatioConfig` defaults.
- `EffectiveRulesResolverTest` — `schemaVersion: 1` auto-normalization & `deepMerge` precedence.
- `ScoreMutationServiceTest` — pure reducer determinism, penalty conversions, cascaded `UNDO`, `BEST_OF_ROUNDS`, `TIME_ONLY`, injury timeout.
- `ProgressionEngineMatrixTest` — `N in {3, 4, 5, 8, 16}` for `BRAZILIAN_REPECHAGE` (including `N=3` `Comp 2 vs Comp 3` & `skipTrueSecondIfAlreadyMet`) and `DOUBLE_ELIMINATION` (`GF-2` reset & auto-skip), plus `SINGLE_ELIMINATION` bronze policies.
- `OperatorAndAdminControllerTest` — overrides, `ADMIN_ONLY` emergency override + audit log, and `409` switch lock.
