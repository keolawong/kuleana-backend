package com.kahua.tournament.service;

import com.kahua.tournament.controller.ModuleAndDivisionController;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class SportAgnosticDivisionMatchingTest {

    @Autowired private TournamentRepository tournamentRepository;
    @Autowired private TournamentModuleRepository moduleRepository;
    @Autowired private ModuleCompetitorRepository moduleCompetitorRepository;
    @Autowired private PersonRepository personRepository;
    @Autowired private DivisionService divisionService;
    @Autowired private ModuleAndDivisionController moduleAndDivisionController;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void openDivisionMatchesAllActiveNonCoachCompetitorsAndSupportsBulkAndCoverage() {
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

        Tournament tournament = tournamentRepository.save(Tournament.builder()
            .orgId(orgId)
            .name("Pickleball Open")
            .startsAtUtc(Instant.parse("2026-06-15T15:00:00Z"))
            .eventTimezone("America/Denver")
            .ageCutoffStrategy("EVENT_START_DATE")
            .settingsJson(objectMapper.createObjectNode())
            .build());

        TournamentModule module = moduleRepository.save(TournamentModule.builder()
            .orgId(orgId)
            .tournamentId(tournament.getId())
            .name("Singles")
            .displayName("Singles")
            .build());

        Person youth = personRepository.save(Person.builder()
            .orgId(orgId)
            .firstName("Alex")
            .lastName("Rivera")
            .dateOfBirth(LocalDate.of(2012, 8, 1)) // 13 on 2026-06-15, 14 on 2026-12-31
            .build());
        Person adult = personRepository.save(Person.builder()
            .orgId(orgId)
            .firstName("Sam")
            .lastName("Taylor")
            .dateOfBirth(LocalDate.of(1995, 3, 10))
            .build());

        moduleCompetitorRepository.save(ModuleCompetitor.builder()
            .orgId(orgId).moduleId(module.getId()).personId(youth.getId()).build());
        moduleCompetitorRepository.save(ModuleCompetitor.builder()
            .orgId(orgId).moduleId(module.getId()).personId(adult.getId()).build());

        // Bulk create 1 division for age <= 13 (matches youth on EVENT_START_DATE, leaves adult unmatched)
        List<Division> created = moduleAndDivisionController.createDivisionsBulk(
            tournament.getId(),
            orgId.toString(),
            Map.of(
                "moduleId", module.getId().toString(),
                "divisions", List.of(
                    Map.of("name", "Youth U13", "minAge", 10, "maxAge", 13, "criteriaJson", Map.of("minAge", 10, "maxAge", 13))
                )
            ),
            auth
        ).getBody();

        assertThat(created).hasSize(1);
        assertThat(created.getFirst().getRankGroupId()).isNull();
        assertThat(created.getFirst().getGenderItemId()).isNull();

        var preview = divisionService.previewDivisionMatches(
            orgId,
            module.getId(),
            Division.builder().orgId(orgId).moduleId(module.getId()).name("Open").build()
        );
        assertThat(preview.matchCount()).isEqualTo(2);

        var coverage = divisionService.getEventCoverageSummary(orgId, module.getId());
        assertThat(coverage.totalCompetitors()).isEqualTo(2);
        assertThat(coverage.matchedCount()).isEqualTo(1);
        assertThat(coverage.unmatchedCount()).isEqualTo(1);
        assertThat(coverage.unmatchedCompetitors()).extracting(Person::getId).containsExactly(adult.getId());

        // Switch strategy to DEC_31_EVENT_YEAR -> youth is 14 on Dec 31, so no longer matches maxAge=13
        tournament.setAgeCutoffStrategy("DEC_31_EVENT_YEAR");
        tournamentRepository.save(tournament);
        assertThat(divisionService.getCompetitorsForDivision(orgId, created.getFirst().getId())).isEmpty();
        } finally {
            OrgContextHolder.clear();
            SecurityContextHolder.clearContext();
        }
    }
}
