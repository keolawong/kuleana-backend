package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class DivisionAssignmentServiceTest {

    @Autowired private TournamentRepository tournamentRepository;
    @Autowired private TournamentModuleRepository moduleRepository;
    @Autowired private DivisionRepository divisionRepository;
    @Autowired private PersonRepository personRepository;
    @Autowired private ModuleCompetitorRepository moduleCompetitorRepository;
    @Autowired private DivisionAssignmentRepository assignmentRepository;
    @Autowired private DivisionRunRepository divisionRunRepository;
    @Autowired private CompetitorEntryRepository competitorEntryRepository;
    @Autowired private DivisionAssignmentService assignmentService;
    @Autowired private BracketService bracketService;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void matchesRangeDoesNotCoerceNullToZero() {
        assertThat(DivisionService.matchesRange(null, BigDecimal.ZERO, BigDecimal.valueOf(99))).isFalse();
        assertThat(DivisionService.matchesRange(null, BigDecimal.valueOf(100), BigDecimal.valueOf(150))).isFalse();
        assertThat(DivisionService.matchesRange(null, null, null)).isTrue();
        assertThat(DivisionService.matchesRange(120.0, BigDecimal.valueOf(100), BigDecimal.valueOf(150))).isTrue();
    }

    @Test
    void autoAssignPersistsAssignedUnmatchedConflictPreservesOverridesAndFeedsBrackets() {
        UUID orgId = UUID.randomUUID();
        Tournament tournament = tournamentRepository.save(Tournament.builder()
            .orgId(orgId)
            .name("Two-Stage Open")
            .startsAtUtc(Instant.parse("2026-06-01T15:00:00Z"))
            .settingsJson(objectMapper.createObjectNode())
            .build());

        TournamentModule module = moduleRepository.save(TournamentModule.builder()
            .orgId(orgId)
            .tournamentId(tournament.getId())
            .name("Sparring")
            .displayName("Sparring")
            .bracketType("SINGLE_ELIMINATION")
            .build());

        Division divLight = divisionRepository.save(Division.builder()
            .orgId(orgId).moduleId(module.getId()).name("Light 100-140")
            .minAge(18).maxAge(35)
            .minWeight(BigDecimal.valueOf(100)).maxWeight(BigDecimal.valueOf(140))
            .minHeight(BigDecimal.ZERO).maxHeight(BigDecimal.valueOf(99))
            .build());
        Division divOverlap = divisionRepository.save(Division.builder()
            .orgId(orgId).moduleId(module.getId()).name("Open Adult 120-200")
            .minAge(18).maxAge(35)
            .minWeight(BigDecimal.valueOf(120)).maxWeight(BigDecimal.valueOf(200))
            .minHeight(BigDecimal.ZERO).maxHeight(BigDecimal.valueOf(99))
            .build());

        // Single match -> ASSIGNED (weight 110, height 68)
        Person singleMatch = personRepository.save(Person.builder()
            .orgId(orgId).firstName("Alice").lastName("One")
            .dateOfBirth(LocalDate.of(2000, 1, 1)).weight(110.0).height(68.0).build());
        // Missing height & weight -> UNMATCHED (must NOT coerce null to 0!)
        Person missingHeight = personRepository.save(Person.builder()
            .orgId(orgId).firstName("Bob").lastName("Missing")
            .dateOfBirth(LocalDate.of(2000, 1, 1)).weight(null).height(null).build());
        // Matches both Light (100-140) and Open Adult (120-200) -> CONFLICT (weight 130, height 70)
        Person conflictPerson = personRepository.save(Person.builder()
            .orgId(orgId).firstName("Cara").lastName("Both")
            .dateOfBirth(LocalDate.of(2000, 1, 1)).weight(130.0).height(70.0).build());

        for (Person p : List.of(singleMatch, missingHeight, conflictPerson)) {
            moduleCompetitorRepository.save(ModuleCompetitor.builder()
                .orgId(orgId).moduleId(module.getId()).personId(p.getId()).build());
        }

        // Stage 1: Auto-assign
        var res = assignmentService.autoAssignTournament(orgId, tournament.getId(), false, null);
        assertThat(res.counts().total()).isEqualTo(3);
        assertThat(res.counts().assigned()).isEqualTo(1);
        assertThat(res.counts().unmatched()).isEqualTo(1);
        assertThat(res.counts().conflict()).isEqualTo(1);

        var unmatchedRow = assignmentRepository
            .findByOrgIdAndTournamentIdAndModuleIdAndPersonId(orgId, tournament.getId(), module.getId(), missingHeight.getId())
            .orElseThrow();
        assertThat(unmatchedRow.getStatus()).isEqualTo(DivisionAssignment.STATUS_UNMATCHED);
        assertThat(unmatchedRow.getDivisionId()).isNull();
        assertThat(unmatchedRow.getMissingFieldsJson().toString()).contains("weight").contains("height");

        var conflictRow = assignmentRepository
            .findByOrgIdAndTournamentIdAndModuleIdAndPersonId(orgId, tournament.getId(), module.getId(), conflictPerson.getId())
            .orElseThrow();
        assertThat(conflictRow.getStatus()).isEqualTo(DivisionAssignment.STATUS_CONFLICT);
        assertThat(conflictRow.getDivisionId()).isNull();
        assertThat(conflictRow.getCandidateDivisionIdsJson()).hasSize(2);

        // Manual override on conflict -> MANUAL_OVERRIDE to divOverlap
        var overridden = assignmentService.overrideAssignment(
            orgId, tournament.getId(), conflictRow.getId(), divOverlap.getId(), "Coach preference", UUID.randomUUID());
        assertThat(overridden.status()).isEqualTo(DivisionAssignment.STATUS_MANUAL_OVERRIDE);
        assertThat(overridden.divisionId()).isEqualTo(divOverlap.getId());

        // Re-running auto-assign with resetOverrides=false preserves MANUAL_OVERRIDE
        var rerunPreserved = assignmentService.autoAssignTournament(orgId, tournament.getId(), false, null);
        assertThat(rerunPreserved.counts().manualOverride()).isEqualTo(1);
        assertThat(rerunPreserved.counts().conflict()).isEqualTo(0);

        // Updating Bob's missing fields auto-reevaluates his non-overridden assignment -> ASSIGNED
        missingHeight.setWeight(105.0);
        missingHeight.setHeight(65.0);
        personRepository.save(missingHeight);
        assignmentService.reevaluateNonOverriddenForPerson(orgId, missingHeight.getId(), null);

        var bobAfter = assignmentRepository
            .findByOrgIdAndTournamentIdAndModuleIdAndPersonId(orgId, tournament.getId(), module.getId(), missingHeight.getId())
            .orElseThrow();
        assertThat(bobAfter.getStatus()).isEqualTo(DivisionAssignment.STATUS_ASSIGNED);
        assertThat(bobAfter.getDivisionId()).isEqualTo(divLight.getId());

        // Stage 2: Generate brackets from persisted assignments (no double-bracketing!)
        List<DivisionRun> runs = bracketService.generateForTournament(orgId, tournament.getId(), false);
        assertThat(runs).hasSize(2);

        DivisionRun lightRun = divisionRunRepository.findByDivisionIdAndOrgIdAndIsActiveTrue(divLight.getId(), orgId).getFirst();
        DivisionRun overlapRun = divisionRunRepository.findByDivisionIdAndOrgIdAndIsActiveTrue(divOverlap.getId(), orgId).getFirst();
        assertThat(competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(lightRun.getId()))
            .extracting(CompetitorEntry::getPersonId)
            .containsExactlyInAnyOrder(singleMatch.getId(), missingHeight.getId());
        assertThat(competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(overlapRun.getId()))
            .extracting(CompetitorEntry::getPersonId)
            .containsExactly(conflictPerson.getId());

        // Reset overrides clears MANUAL_OVERRIDE back to CONFLICT
        var reset = assignmentService.autoAssignTournament(orgId, tournament.getId(), true, null);
        assertThat(reset.counts().manualOverride()).isEqualTo(0);
        assertThat(reset.counts().conflict()).isEqualTo(1);
    }
}
