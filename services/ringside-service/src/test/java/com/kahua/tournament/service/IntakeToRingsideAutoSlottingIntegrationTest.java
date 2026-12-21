package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kahua.tournament.service.IntakeIntegrationService.IntakeSyncRequest;
import com.kahua.tournament.service.IntakeIntegrationService.SelectionItem;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class IntakeToRingsideAutoSlottingIntegrationTest {

    @Autowired private TournamentRepository tournamentRepository;
    @Autowired private TournamentModuleRepository moduleRepository;
    @Autowired private DivisionRepository divisionRepository;
    @Autowired private DivisionRunRepository divisionRunRepository;
    @Autowired private CompetitorEntryRepository competitorEntryRepository;
    @Autowired private MatchOrHeatRepository matchOrHeatRepository;
    @Autowired private BracketAuditLogRepository bracketAuditLogRepository;
    @Autowired private PendingRosterChangeRepository pendingRosterChangeRepository;
    @Autowired private IntakeIntegrationService intakeIntegrationService;
    @Autowired private BracketService bracketService;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void autoSlotsReseedsCustomizedBracketsAndFreezesInProgressBrackets() {
        UUID orgId = UUID.randomUUID();
        UUID formId = UUID.randomUUID();
        String jobRef = UUID.randomUUID().toString();

        Tournament tournament = tournamentRepository.save(Tournament.builder()
            .orgId(orgId)
            .name("Live Auto-Slot Open")
            .sourceFormId(formId)
            .settingsJson(objectMapper.createObjectNode())
            .build());

        TournamentModule module = moduleRepository.save(TournamentModule.builder()
            .orgId(orgId)
            .tournamentId(tournament.getId())
            .sourceFormId(formId)
            .sourceIntakeJobId(jobRef)
            .name("Open Division")
            .displayName("Open Division")
            .build());

        Division division = divisionRepository.save(Division.builder()
            .orgId(orgId)
            .moduleId(module.getId())
            .name("Adult Open (18+)")
            .minAge(18)
            .maxAge(40)
            .build());

        // 1. Register 3 eligible competitors -> auto-slotted into QUEUED bracket
        for (int i = 1; i <= 3; i++) {
            var res = intakeIntegrationService.processIntakeSync(new IntakeSyncRequest(
                orgId, formId, tournament.getId(), null, UUID.randomUUID(),
                "SUBMISSION_CONFIRMED", "SUBMITTED", true,
                "Fighter" + i, "Last" + i, "f" + i + "@example.com", "2000-01-01",
                160.0, null, "Open", null, "School " + i, "Austin", "TX", null,
                objectMapper.createObjectNode(),
                List.of(new SelectionItem(UUID.randomUUID(), "Register", null, jobRef, "Open Division"))
            ));
            assertThat(res.get("autoSlottedCount")).isEqualTo(1);
        }

        List<DivisionRun> runs = divisionRunRepository.findByDivisionIdAndOrgIdAndIsActiveTrue(division.getId(), orgId);
        assertThat(runs).hasSize(1);
        DivisionRun run = runs.getFirst();
        assertThat(competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(run.getId())).hasSize(3);

        // 2. Admin customizes bracket via Round-1 slot swap -> isCustomized = true
        List<MatchOrHeat> r1Matches = matchOrHeatRepository
            .findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(run.getId())
            .stream().filter(m -> m.getRoundNumber() == 1).toList();
        assertThat(r1Matches).hasSize(2);
        bracketService.swapRound1Slots(
            orgId, run.getId(), r1Matches.get(0).getId(), 1, r1Matches.get(1).getId(), 1, UUID.randomUUID());

        DivisionRun customized = divisionRunRepository.findById(run.getId()).orElseThrow();
        assertThat(customized.isCustomized()).isTrue();

        // 3. Req 8: 4th eligible competitor arrives -> auto-reseed overrides customization & logs snapshot
        intakeIntegrationService.processIntakeSync(new IntakeSyncRequest(
            orgId, formId, tournament.getId(), null, UUID.randomUUID(),
            "SUBMISSION_CONFIRMED", "SUBMITTED", true,
            "Fighter4", "Last4", "f4@example.com", "1999-05-05",
            165.0, null, "Open", null, "School 4", "Dallas", "TX", null,
            objectMapper.createObjectNode(),
            List.of(new SelectionItem(UUID.randomUUID(), "Register", null, jobRef, "Open Division"))
        ));

        DivisionRun reseeded = divisionRunRepository.findById(run.getId()).orElseThrow();
        assertThat(reseeded.isCustomized()).isFalse();
        assertThat(reseeded.getReseedNoticeJson()).isNotNull();
        assertThat(reseeded.getReseedNoticeJson().get("previousCustomized").asBoolean()).isTrue();
        assertThat(competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(run.getId())).hasSize(4);

        List<BracketAuditLog> logs = bracketAuditLogRepository.findByDivisionRunIdOrderByCreatedAtUtcDesc(run.getId());
        assertThat(logs.stream().anyMatch(l -> "AUTO_RESEED".equals(l.getActionType()) && l.isWasCustomized())).isTrue();

        // 4. Out-of-range competitor (age 10) -> queued as UNMATCHED_COMPETITOR
        var unmatchedRes = intakeIntegrationService.processIntakeSync(new IntakeSyncRequest(
            orgId, formId, tournament.getId(), null, UUID.randomUUID(),
            "SUBMISSION_CONFIRMED", "SUBMITTED", true,
            "Kid", "Outlier", "kid@example.com", "2016-01-01",
            80.0, null, "Open", null, "School X", "Austin", "TX", null,
            objectMapper.createObjectNode(),
            List.of(new SelectionItem(UUID.randomUUID(), "Register", null, jobRef, "Open Division"))
        ));
        assertThat(unmatchedRes.get("unmatchedCount")).isEqualTo(1);
        assertThat(intakeIntegrationService.getUnmatchedCompetitors(orgId, tournament.getId())).hasSize(1);

        // 5. Live bracket freeze: IN_PROGRESS bracket queues 5th competitor to LATE_REGISTRATION
        reseeded.setStatus("IN_PROGRESS");
        divisionRunRepository.save(reseeded);

        var frozenRes = intakeIntegrationService.processIntakeSync(new IntakeSyncRequest(
            orgId, formId, tournament.getId(), null, UUID.randomUUID(),
            "SUBMISSION_CONFIRMED", "SUBMITTED", true,
            "Late", "Arrival", "late@example.com", "2001-01-01",
            170.0, null, "Open", null, "School 5", "Austin", "TX", null,
            objectMapper.createObjectNode(),
            List.of(new SelectionItem(UUID.randomUUID(), "Register", null, jobRef, "Open Division"))
        ));
        assertThat(frozenRes.get("frozenCount")).isEqualTo(1);
        assertThat(competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(run.getId())).hasSize(4);
        assertThat(pendingRosterChangeRepository
            .findByTournamentIdAndChangeTypeAndStatusOrderByCreatedAtUtcDesc(tournament.getId(), "LATE_REGISTRATION", "PENDING"))
            .hasSize(1);
    }
}
