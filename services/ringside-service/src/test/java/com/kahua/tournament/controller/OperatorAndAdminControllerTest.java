package com.kahua.tournament.controller;

import com.kahua.tournament.dto.ScoreDtos.*;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.context.OrgContextHolder;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class OperatorAndAdminControllerTest {

    @Autowired private AdminTournamentController adminController;
    @Autowired private ModuleAndDivisionController moduleAndDivisionController;
    @Autowired private OperatorRingController operatorController;
    @Autowired private InternalTournamentController internalController;
    @Autowired private DivisionRunRepository divisionRunRepository;
    @Autowired private MatchOrHeatRepository matchOrHeatRepository;
    @Autowired private BracketAuditLogRepository bracketAuditLogRepository;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void adminAndOperatorLifecycleLocksRulesAndHandlesConflicts() {
        UUID orgId = UUID.randomUUID();
        var auth = new UsernamePasswordAuthenticationToken(
            "director", "n/a",
            List.of(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("ORG_" + orgId))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
        OrgContextHolder.set(new OrgContext(
            UUID.randomUUID(), "director", orgId, false, false,
            Set.of(PlatformRole.ORG_ADMIN),
            Map.of(SubApp.RINGSIDE, AccessTier.MANAGER),
            List.of()
        ));
        try {
            Tournament t = adminController.createTournament(orgId.toString(), Map.of("name", "Pacific Cup"), auth).getBody();
            assertThat(t).isNotNull();

            Ring ring = adminController.createRing(t.getId(), orgId.toString(), Map.of("name", "Ring 1", "displayOrder", 1), auth).getBody();
            EventConfig cfg = adminController.createEventConfig(t.getId(), orgId.toString(), Map.of(
                "code", "SPARRING",
                "name", "Point Sparring",
                "scoringEngineType", "SINGLE_ELIMINATION",
                "scoreboardTemplate", "SPARRING_MATCH",
                "rulesJson", Map.of("type", "SPARRING", "rounds", 2, "roundDurationSec", 120)
            ), auth).getBody();

            DivisionRun div = divisionRunRepository.save(DivisionRun.builder()
                .orgId(orgId).tournamentId(t.getId()).eventConfigId(cfg.getId()).name("Black Belt Men").build());

            adminController.assignDivisionToRing(t.getId(), div.getId(), orgId.toString(), Map.of("ringId", ring.getId().toString()), auth);
            DivisionRun started = operatorController.startDivisionOnRing(t.getId(), ring.getId(), div.getId(), orgId.toString(), auth).getBody();
            assertThat(started).isNotNull();
            assertThat(started.getStatus()).isEqualTo("IN_PROGRESS");
            assertThat(started.getRulesLockedAtUtc()).isNotNull();
            assertThat(started.getLockedRulesJson().get("schemaVersion").asInt()).isEqualTo(2);
            assertThat(started.getLockedRulesJson().get("clockConfig").get("roundDurationSec").asInt()).isEqualTo(120);

            adminController.setBroadcastBanner(t.getId(), orgId.toString(), Map.of("message", "Lunch at 12:30 PM"), auth);

            MatchOrHeat match = matchOrHeatRepository.save(MatchOrHeat.builder()
                .orgId(orgId).divisionRunId(div.getId())
                .participantsJson(objectMapper.valueToTree(Map.of("red", Map.of("score", 0), "blue", Map.of("score", 0))))
                .clockStateJson(objectMapper.createObjectNode())
                .build());

            var conflictResp = operatorController.submitEvents(
                t.getId(), orgId.toString(),
                new BatchScoreEventRequest(List.of(new ScoreEventCommand(
                    UUID.randomUUID(), ring.getId(), match.getId(), "SCORE_AWARDED",
                    objectMapper.valueToTree(Map.of("side", "red", "delta", 1)), null, 999L
                ))),
                auth
            );
            assertThat(conflictResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

            assertThatThrownBy(() -> internalController.ingestFromVenueHub(
                t.getId(), "bad-key", orgId,
                new BatchScoreEventRequest(List.of(new ScoreEventCommand(
                    UUID.randomUUID(), ring.getId(), match.getId(), "SCORE_AWARDED",
                    objectMapper.createObjectNode(), null, null
                )))
            )).isInstanceOf(ResponseStatusException.class);
        } finally {
            OrgContextHolder.clear();
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void divisionOverridesBulkApplyAdminEmergencyUnlockAndInProgressSwitchLock() {
        UUID orgId = UUID.randomUUID();
        var adminAuth = new UsernamePasswordAuthenticationToken(
            "director", "n/a",
            List.of(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("ORG_" + orgId))
        );
        var operatorAuth = new UsernamePasswordAuthenticationToken(
            "ring_op", "n/a",
            List.of(new SimpleGrantedAuthority("ROLE_OPERATOR"), new SimpleGrantedAuthority("ORG_" + orgId))
        );
        SecurityContextHolder.getContext().setAuthentication(adminAuth);
        OrgContextHolder.set(new OrgContext(
            UUID.randomUUID(), "director", orgId, false, false,
            Set.of(PlatformRole.ORG_ADMIN),
            Map.of(SubApp.RINGSIDE, AccessTier.MANAGER),
            List.of()
        ));
        try {
            Tournament t = adminController.createTournament(orgId.toString(), Map.of("name", "Aloha Open"), adminAuth).getBody();
            Ring ring = adminController.createRing(t.getId(), orgId.toString(), Map.of("name", "Ring A", "displayOrder", 1), adminAuth).getBody();
            EventConfig cfg = adminController.createEventConfig(t.getId(), orgId.toString(), Map.of(
                "code", "POINTS_V2",
                "name", "Points Event",
                "scoringEngineType", "SINGLE_ELIMINATION",
                "scoreboardTemplate", "ADAPTIVE_V2",
                "rulesJson", Map.of(
                    "schemaVersion", 2,
                    "scoringMode", "POINTS",
                    "clockConfig", Map.of("roundDurationSec", 180, "rounds", 3)
                )
            ), adminAuth).getBody();

            TournamentModule mod = moduleAndDivisionController.createModule(t.getId(), orgId.toString(), Map.of(
                "name", "Sparring",
                "eventConfigId", cfg.getId().toString()
            ), adminAuth).getBody();

            Division div1 = moduleAndDivisionController.createDivision(t.getId(), orgId.toString(), Map.of(
                "moduleId", mod.getId().toString(),
                "name", "Youth 8-9"
            ), adminAuth).getBody();
            Division div2 = moduleAndDivisionController.createDivision(t.getId(), orgId.toString(), Map.of(
                "moduleId", mod.getId().toString(),
                "name", "Youth 10-11"
            ), adminAuth).getBody();

            // Bulk-apply 90s override to both youth divisions
            var bulkResp = moduleAndDivisionController.bulkApplyDivisionRuleOverrides(
                t.getId(), orgId.toString(),
                new BulkRuleOverrideRequest(
                    List.of(div1.getId(), div2.getId()),
                    objectMapper.valueToTree(Map.of("clockConfig", Map.of("roundDurationSec", 90))),
                    "MERGE"
                ),
                adminAuth
            ).getBody();
            assertThat(bulkResp).hasSize(2);
            assertThat(bulkResp.get(0).effectiveRules().get("clockConfig").get("roundDurationSec").asInt()).isEqualTo(90);
            assertThat(bulkResp.get(1).effectiveRules().get("clockConfig").get("roundDurationSec").asInt()).isEqualTo(90);

            // Start division run linked to div1 -> locks 90s snapshot
            DivisionRun run = divisionRunRepository.save(DivisionRun.builder()
                .orgId(orgId).tournamentId(t.getId()).divisionId(div1.getId())
                .eventConfigId(cfg.getId()).name("Youth 8-9").build());
            DivisionRun started = operatorController.startDivisionOnRing(t.getId(), ring.getId(), run.getId(), orgId.toString(), adminAuth).getBody();
            assertThat(started.getLockedRulesJson().get("clockConfig").get("roundDurationSec").asInt()).isEqualTo(90);

            // Operator role MUST be rejected from ADMIN_ONLY emergency override
            SecurityContextHolder.getContext().setAuthentication(operatorAuth);
            OrgContextHolder.set(new OrgContext(
                UUID.randomUUID(), "ring_op", orgId, false, false,
                Set.of(),
                Map.of(SubApp.RINGSIDE, AccessTier.OPERATOR),
                List.of()
            ));
            assertThatThrownBy(() -> adminController.emergencyUnlockAndOverride(
                t.getId(), run.getId(), orgId.toString(),
                new EmergencyRuleOverrideRequest("REFEREE_DIRECTIVE", "Shorten round",
                    objectMapper.valueToTree(Map.of("clockConfig", Map.of("roundDurationSec", 60))), null),
                operatorAuth
            )).isInstanceOf(AccessDeniedException.class);

            // Admin emergency override with reasonCode succeeds and logs audit entry
            SecurityContextHolder.getContext().setAuthentication(adminAuth);
            OrgContextHolder.set(new OrgContext(
                UUID.randomUUID(), "director", orgId, false, false,
                Set.of(PlatformRole.ORG_ADMIN),
                Map.of(SubApp.RINGSIDE, AccessTier.MANAGER),
                List.of()
            ));
            EffectiveRulesResponse overridden = adminController.emergencyUnlockAndOverride(
                t.getId(), run.getId(), orgId.toString(),
                new EmergencyRuleOverrideRequest("SCHEDULE_COMPRESSION", "Finals shortened to 60s",
                    objectMapper.valueToTree(Map.of("clockConfig", Map.of("roundDurationSec", 60))), null),
                adminAuth
            ).getBody();
            assertThat(overridden).isNotNull();
            assertThat(overridden.effectiveRules().get("clockConfig").get("roundDurationSec").asInt()).isEqualTo(60);
            assertThat(bracketAuditLogRepository.findByDivisionRunIdAndOrgIdOrderByCreatedAtUtcDesc(run.getId(), orgId))
                .anyMatch(log -> "EMERGENCY_RULE_OVERRIDE".equals(log.getActionType())
                    && "SCHEDULE_COMPRESSION".equals(log.getReasonCode()));

            // Strict In-Progress Switch Lock: create LIVE match1 and STAGED match2 -> loading match2 must return 409 CONFLICT
            MatchOrHeat match1 = matchOrHeatRepository.save(MatchOrHeat.builder()
                .orgId(orgId).divisionRunId(run.getId()).status("LIVE")
                .participantsJson(objectMapper.createObjectNode()).clockStateJson(objectMapper.createObjectNode()).build());
            MatchOrHeat match2 = matchOrHeatRepository.save(MatchOrHeat.builder()
                .orgId(orgId).divisionRunId(run.getId()).status("STAGED")
                .participantsJson(objectMapper.createObjectNode()).clockStateJson(objectMapper.createObjectNode()).build());

            var switchResp = operatorController.loadMatchOntoRing(t.getId(), ring.getId(), match2.getId(), orgId.toString(), adminAuth);
            assertThat(switchResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

            // Ring state payload includes effectiveRules, lockedRules, and tournament metadata
            @SuppressWarnings("unchecked")
            Map<String, Object> ringState = (Map<String, Object>) operatorController.getRingState(t.getId(), ring.getId(), orgId.toString(), adminAuth).getBody();
            assertThat(ringState).containsKeys("tournament", "ring", "effectiveRules", "lockedRules", "competitors", "matches");
        } finally {
            OrgContextHolder.clear();
            SecurityContextHolder.clearContext();
        }
    }
}
