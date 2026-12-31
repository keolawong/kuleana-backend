package com.kahua.tournament.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class TrackerEventClientTest {

    private MockRestServiceServer server;
    private TrackerEventClient client;
    private ObjectMapper objectMapper;
    private UUID orgId;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new TrackerEventClient(builder, objectMapper);
        ReflectionTestUtils.setField(client, "trackerBaseUrl", "http://tracker.local:8082");
        ReflectionTestUtils.setField(client, "enabled", true);
        ReflectionTestUtils.setField(client, "internalServiceKey", "test-internal-service-key-1234");
        orgId = UUID.randomUUID();
    }

    @Test
    void emitsTournamentDivisionBracketAndMatchFourLevelHierarchy() {
        UUID tournamentId = UUID.randomUUID();
        UUID divisionId = UUID.randomUUID();
        UUID bracketId = UUID.randomUUID();
        UUID matchId = UUID.randomUUID();

        // 0. TOURNAMENT_LIFECYCLE (root)
        server.expect(requestTo("http://tracker.local:8082/api/internal/ingest/events"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-Internal-Service-Key", "test-internal-service-key-1234"))
            .andExpect(header("X-Org-Id", orgId.toString()))
            .andExpect(jsonPath("$.processDefCode").value("TOURNAMENT_LIFECYCLE"))
            .andExpect(jsonPath("$.externalId").value(tournamentId.toString()))
            .andExpect(jsonPath("$.stepKey").value("CREATED"))
            .andExpect(jsonPath("$.action").value("START"))
            .andExpect(jsonPath("$.idempotencyKey").value("ringside:tournament:" + tournamentId + ":CREATED:init"))
            .andExpect(jsonPath("$.parentProcessDefCode").doesNotExist())
            .andExpect(jsonPath("$.payload.who.actorType").value("USER"))
            .andExpect(jsonPath("$.payload.what.sourceService").value("ringside-service"))
            .andExpect(jsonPath("$.payload.what.entityType").value("TOURNAMENT"))
            .andExpect(jsonPath("$.payload.when.occurredAt").exists())
            .andExpect(jsonPath("$.payload.delta.after.tournamentId").value(tournamentId.toString()))
            .andExpect(jsonPath("$.payload.why.reasonCode").value("TOURNAMENT_CREATED"))
            .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body("{}"));

        // 1. DIVISION_LIFECYCLE (child of TOURNAMENT_LIFECYCLE)
        server.expect(requestTo("http://tracker.local:8082/api/internal/ingest/events"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-Internal-Service-Key", "test-internal-service-key-1234"))
            .andExpect(header("X-Org-Id", orgId.toString()))
            .andExpect(jsonPath("$.processDefCode").value("DIVISION_LIFECYCLE"))
            .andExpect(jsonPath("$.externalId").value(divisionId.toString()))
            .andExpect(jsonPath("$.stepKey").value("CREATED"))
            .andExpect(jsonPath("$.action").value("START"))
            .andExpect(jsonPath("$.idempotencyKey").value("ringside:division:" + divisionId + ":CREATED:init"))
            .andExpect(jsonPath("$.parentProcessDefCode").value("TOURNAMENT_LIFECYCLE"))
            .andExpect(jsonPath("$.parentExternalId").value(tournamentId.toString()))
            .andExpect(jsonPath("$.payload.who.actorType").value("USER"))
            .andExpect(jsonPath("$.payload.what.sourceService").value("ringside-service"))
            .andExpect(jsonPath("$.payload.what.entityType").value("DIVISION"))
            .andExpect(jsonPath("$.payload.when.occurredAt").exists())
            .andExpect(jsonPath("$.payload.delta.after.divisionId").value(divisionId.toString()))
            .andExpect(jsonPath("$.payload.why.reasonCode").value("DIVISION_CREATED"))
            .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body("{}"));

        // 2. BRACKET_LIFECYCLE (child of DIVISION_LIFECYCLE)
        server.expect(requestTo("http://tracker.local:8082/api/internal/ingest/events"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-Internal-Service-Key", "test-internal-service-key-1234"))
            .andExpect(header("X-Org-Id", orgId.toString()))
            .andExpect(jsonPath("$.processDefCode").value("BRACKET_LIFECYCLE"))
            .andExpect(jsonPath("$.externalId").value(bracketId.toString()))
            .andExpect(jsonPath("$.parentProcessDefCode").value("DIVISION_LIFECYCLE"))
            .andExpect(jsonPath("$.parentExternalId").value(divisionId.toString()))
            .andExpect(jsonPath("$.stepKey").value("GENERATED"))
            .andExpect(jsonPath("$.idempotencyKey").value("ringside:bracket:" + bracketId + ":GENERATED:init"))
            .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body("{}"));

        // 3. MATCH_LIFECYCLE (child of BRACKET_LIFECYCLE)
        server.expect(requestTo("http://tracker.local:8082/api/internal/ingest/events"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-Internal-Service-Key", "test-internal-service-key-1234"))
            .andExpect(header("X-Org-Id", orgId.toString()))
            .andExpect(jsonPath("$.processDefCode").value("MATCH_LIFECYCLE"))
            .andExpect(jsonPath("$.externalId").value(matchId.toString()))
            .andExpect(jsonPath("$.parentProcessDefCode").value("BRACKET_LIFECYCLE"))
            .andExpect(jsonPath("$.parentExternalId").value(bracketId.toString()))
            .andExpect(jsonPath("$.stepKey").value("COMPLETED"))
            .andExpect(jsonPath("$.action").value("COMPLETE"))
            .andExpect(jsonPath("$.idempotencyKey").value("ringside:match:" + matchId + ":COMPLETED:win-1"))
            .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body("{}"));

        client.emitTournamentHop(
            orgId, tournamentId, "CREATED", "START", "PLANNING",
            "user-123", "USER", List.of("ADMIN"),
            "TOURNAMENT_CREATED", "Tournament created", "init",
            null, Map.of("tournamentId", tournamentId.toString(), "status", "PLANNING")
        );
        client.emitDivisionHop(
            orgId, tournamentId, divisionId, "CREATED", "START", "CREATED",
            "user-123", "USER", List.of("ADMIN"),
            "DIVISION_CREATED", "Division created", "init",
            null, Map.of("divisionId", divisionId.toString())
        );
        client.emitBracketHop(
            orgId, divisionId, bracketId, "GENERATED", "START", "QUEUED",
            "system", "SYSTEM", List.of("SYSTEM"),
            "BRACKET_GENERATED", "Bracket generated", "init",
            null, Map.of("bracketId", bracketId.toString())
        );
        client.emitMatchHop(
            orgId, divisionId, bracketId, true, matchId,
            "COMPLETED", "COMPLETE", "COMPLETED",
            "system", "SYSTEM", List.of("SYSTEM"),
            "MATCH_COMPLETED", "Match outcome rollup", "win-1",
            null, Map.of("matchId", matchId.toString(), "status", "COMPLETED")
        );

        server.verify();
    }

    @Test
    void emitsDivisionWithoutTournamentIdAsRoot() {
        UUID divisionId = UUID.randomUUID();

        server.expect(requestTo("http://tracker.local:8082/api/internal/ingest/events"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.processDefCode").value("DIVISION_LIFECYCLE"))
            .andExpect(jsonPath("$.externalId").value(divisionId.toString()))
            .andExpect(jsonPath("$.parentProcessDefCode").doesNotExist())
            .andExpect(jsonPath("$.parentExternalId").doesNotExist())
            .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body("{}"));

        client.emitDivisionHop(
            orgId, divisionId, "CREATED", "START", "CREATED",
            "user-123", "USER", List.of("ADMIN"),
            "DIVISION_CREATED", "Division created", "init",
            null, Map.of("divisionId", divisionId.toString())
        );

        server.verify();
    }

    @Test
    void emitsTournamentLifecycleTransitionsWithoutPii() {
        UUID tournamentId = UUID.randomUUID();

        server.expect(requestTo("http://tracker.local:8082/api/internal/ingest/events"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.processDefCode").value("TOURNAMENT_LIFECYCLE"))
            .andExpect(jsonPath("$.externalId").value(tournamentId.toString()))
            .andExpect(jsonPath("$.stepKey").value("STARTED"))
            .andExpect(jsonPath("$.action").value("ADVANCE"))
            .andExpect(jsonPath("$.payload.delta.before.status").value("PLANNING"))
            .andExpect(jsonPath("$.payload.delta.after.status").value("IN_PROGRESS"))
            .andExpect(content().string(not(containsString("admin@example.com"))))
            .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body("{}"));

        server.expect(requestTo("http://tracker.local:8082/api/internal/ingest/events"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.processDefCode").value("TOURNAMENT_LIFECYCLE"))
            .andExpect(jsonPath("$.externalId").value(tournamentId.toString()))
            .andExpect(jsonPath("$.stepKey").value("COMPLETED"))
            .andExpect(jsonPath("$.action").value("COMPLETE"))
            .andExpect(jsonPath("$.payload.delta.before.status").value("IN_PROGRESS"))
            .andExpect(jsonPath("$.payload.delta.after.status").value("COMPLETED"))
            .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body("{}"));

        client.emitTournamentHop(
            orgId, tournamentId, "STARTED", "ADVANCE", "IN_PROGRESS",
            "admin@example.com", "USER", List.of("ADMIN"),
            "TOURNAMENT_STARTED", "Tournament started", "start-1",
            Map.of("status", "PLANNING"),
            Map.of("tournamentId", tournamentId.toString(), "status", "IN_PROGRESS", "email", "admin@example.com")
        );
        client.emitTournamentHop(
            orgId, tournamentId, "COMPLETED", "COMPLETE", "COMPLETED",
            "admin-1", "USER", List.of("ADMIN"),
            "TOURNAMENT_COMPLETED", "Tournament completed", "complete-1",
            Map.of("status", "IN_PROGRESS"),
            Map.of("tournamentId", tournamentId.toString(), "status", "COMPLETED")
        );

        server.verify();
    }

    @Test
    void emitsNonBracketMatchDirectlyUnderDivisionLifecycle() {
        UUID divisionId = UUID.randomUUID();
        UUID heatRunId = UUID.randomUUID();
        UUID matchId = UUID.randomUUID();

        server.expect(requestTo("http://tracker.local:8082/api/internal/ingest/events"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.processDefCode").value("MATCH_LIFECYCLE"))
            .andExpect(jsonPath("$.externalId").value(matchId.toString()))
            .andExpect(jsonPath("$.parentProcessDefCode").value("DIVISION_LIFECYCLE"))
            .andExpect(jsonPath("$.parentExternalId").value(divisionId.toString()))
            .andExpect(jsonPath("$.stepKey").value("STARTED"))
            .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body("{}"));

        client.emitMatchHop(
            orgId, divisionId, heatRunId, false, matchId,
            "STARTED", "ADVANCE", "IN_PROGRESS",
            "op-1", "USER", List.of("OPERATOR"),
            "MATCH_STARTED", "Heat started", "start-1",
            null, Map.of("matchId", matchId.toString())
        );

        server.verify();
        assertThat(TrackerEventClient.isBracketRun("INDIVIDUAL_HEAT")).isFalse();
        assertThat(TrackerEventClient.isBracketRun("ATTEMPT_RATIO")).isFalse();
        assertThat(TrackerEventClient.isBracketRun("ROUND_ROBIN")).isFalse();
        assertThat(TrackerEventClient.isBracketRun("SINGLE_ELIMINATION")).isTrue();
    }

    @Test
    void stripsAllPiiKeysAndRawEmailActorId() {
        UUID divisionId = UUID.randomUUID();
        Map<String, Object> dirtyAfter = new LinkedHashMap<>();
        dirtyAfter.put("divisionId", divisionId.toString());
        dirtyAfter.put("firstName", "Alice");
        dirtyAfter.put("last_name", "Smith");
        dirtyAfter.put("displayName", "Alice Smith");
        dirtyAfter.put("email", "alice@example.com");
        dirtyAfter.put("phoneNumber", "555-0199");
        dirtyAfter.put("dateOfBirth", "2010-05-01");
        dirtyAfter.put("guardian", "Bob Smith");
        dirtyAfter.put("notes", "sensitive note");
        dirtyAfter.put("signature", "raw-sig");
        dirtyAfter.put("status", "IN_PROGRESS");

        JsonNode payload = client.buildCanonicalPayload(
            "admin@example.com", "USER", List.of("ADMIN"),
            "DIVISION", divisionId.toString(), "Status update",
            java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC),
            null, dirtyAfter,
            "TEST", null, divisionId.toString()
        );

        assertThat(payload.path("who").path("actorId").asString()).isEqualTo("ringside-service");
        JsonNode afterNode = payload.path("delta").path("after");
        assertThat(afterNode.has("divisionId")).isTrue();
        assertThat(afterNode.has("status")).isTrue();
        assertThat(afterNode.has("firstName")).isFalse();
        assertThat(afterNode.has("last_name")).isFalse();
        assertThat(afterNode.has("displayName")).isFalse();
        assertThat(afterNode.has("email")).isFalse();
        assertThat(afterNode.has("phoneNumber")).isFalse();
        assertThat(afterNode.has("dateOfBirth")).isFalse();
        assertThat(afterNode.has("guardian")).isFalse();
        assertThat(afterNode.has("notes")).isFalse();
        assertThat(afterNode.has("signature")).isFalse();
    }

    @Test
    void emitsAuditOnlyEventToInternalAuditEndpoint() {
        UUID tournamentId = UUID.randomUUID();

        server.expect(requestTo("http://tracker.local:8082/api/internal/ingest/audit"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-Internal-Service-Key", "test-internal-service-key-1234"))
            .andExpect(header("X-Org-Id", orgId.toString()))
            .andExpect(jsonPath("$.action").value("BULK_RULE_OVERRIDE_APPLIED"))
            .andExpect(jsonPath("$.entityType").value("TOURNAMENT_RULES"))
            .andExpect(jsonPath("$.entityId").value(tournamentId.toString()))
            .andExpect(jsonPath("$.idempotencyKey").value("ringside:audit:tournament_rules:" + tournamentId + ":BULK_RULE_OVERRIDE_APPLIED:bulk-3"))
            .andExpect(content().string(not(containsString("alice@example.com"))))
            .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body("{}"));

        client.emitAudit(
            orgId, "BULK_RULE_OVERRIDE_APPLIED", TrackerEventClient.ENTITY_TOURNAMENT_RULES,
            tournamentId.toString(), "admin-uuid-1", "USER", List.of("ADMIN"),
            "BULK_RULE_OVERRIDE", "bulk-3",
            null, Map.of("divisionCount", 3, "email", "alice@example.com")
        );

        server.verify();
    }

    @Test
    void swallowsServerErrorsAndDoesNotThrow() {
        UUID divisionId = UUID.randomUUID();

        server.expect(requestTo("http://tracker.local:8082/api/internal/ingest/events"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("tracker down"));

        server.expect(requestTo("http://tracker.local:8082/api/internal/ingest/audit"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("unavailable"));

        assertThatCode(() -> client.emitDivisionHop(
            orgId, divisionId, "CREATED", "START", "CREATED",
            "system", "SYSTEM", List.of("SYSTEM"),
            "INIT", "Division created", "1", null, Map.of("divisionId", divisionId.toString())
        )).doesNotThrowAnyException();

        assertThatCode(() -> client.emitAudit(
            orgId, "TOURNAMENT_CONFIG_CHANGED", TrackerEventClient.ENTITY_TOURNAMENT_SETUP,
            divisionId.toString(), "admin-1", "USER", List.of("ADMIN"),
            "UPDATE", "1", null, Map.of("status", "PLANNING")
        )).doesNotThrowAnyException();

        server.verify();
    }
}
