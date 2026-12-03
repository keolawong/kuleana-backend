package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DivisionServiceTest {

    @Mock private DivisionRepository divisionRepository;
    @Mock private TournamentModuleRepository moduleRepository;
    @Mock private TournamentRepository tournamentRepository;
    @Mock private ModuleCompetitorRepository moduleCompetitorRepository;
    @Mock private PersonRepository personRepository;
    @Mock private RankGroupRankRepository rankGroupRankRepository;
    @Mock private PersonRoleRepository personRoleRepository;
    @Mock private TournamentRoleRepository roleRepository;

    @InjectMocks
    private DivisionService divisionService;

    @Test
    void matchesAge_usesDec31Cutoff() {
        LocalDate dec31 = LocalDate.of(2026, 12, 31);
        // Born Dec 15, 2016 -> turns 10 on Dec 15, 2026 -> competition age is 10
        assertTrue(DivisionService.matchesAge(LocalDate.of(2016, 12, 15), dec31, 10, 11));
        assertFalse(DivisionService.matchesAge(LocalDate.of(2016, 12, 15), dec31, 8, 9));
        // Null DOB fails when age bounds exist
        assertFalse(DivisionService.matchesAge(null, dec31, 10, 11));
        // Null DOB passes when no age bounds exist
        assertTrue(DivisionService.matchesAge(null, dec31, null, null));
    }

    @Test
    void getCompetitorsForDivision_filtersByCriteriaAndExcludesCoachOnly() {
        UUID orgId = UUID.randomUUID();
        UUID tournamentId = UUID.randomUUID();
        UUID moduleId = UUID.randomUUID();
        UUID divisionId = UUID.randomUUID();
        UUID rankGroupId = UUID.randomUUID();
        UUID rankId = UUID.randomUUID();
        UUID genderId = UUID.randomUUID();
        UUID coachRoleId = UUID.randomUUID();
        UUID athleteRoleId = UUID.randomUUID();

        UUID athleteId = UUID.randomUUID();
        UUID coachOnlyId = UUID.randomUUID();
        UUID wrongWeightId = UUID.randomUUID();

        Division division = Division.builder()
            .id(divisionId).orgId(orgId).moduleId(moduleId)
            .rankGroupId(rankGroupId).genderItemId(genderId)
            .name("10-11 Male").minAge(10).maxAge(11)
            .minWeight(BigDecimal.valueOf(60)).maxWeight(BigDecimal.valueOf(80))
            .build();
        TournamentModule module = TournamentModule.builder()
            .id(moduleId).orgId(orgId).tournamentId(tournamentId).name("Sparring").build();
        Tournament tournament = Tournament.builder()
            .id(tournamentId).orgId(orgId).name("Spring Open")
            .startsAtUtc(Instant.parse("2026-04-15T15:00:00Z")).build();

        Person athlete = Person.builder()
            .id(athleteId).orgId(orgId).firstName("Kai").lastName("Tanaka")
            .genderItemId(genderId).rankId(rankId)
            .dateOfBirth(LocalDate.of(2015, 6, 1)).weight(70.0).isActive(true).build();
        Person coachOnly = Person.builder()
            .id(coachOnlyId).orgId(orgId).firstName("Sensei").lastName("Lee")
            .genderItemId(genderId).rankId(rankId)
            .dateOfBirth(LocalDate.of(2015, 6, 1)).weight(70.0).isActive(true).build();
        Person wrongWeight = Person.builder()
            .id(wrongWeightId).orgId(orgId).firstName("Sam").lastName("Chen")
            .genderItemId(genderId).rankId(rankId)
            .dateOfBirth(LocalDate.of(2015, 6, 1)).weight(95.0).isActive(true).build();

        when(divisionRepository.findByIdAndOrgId(divisionId, orgId)).thenReturn(Optional.of(division));
        when(moduleRepository.findByIdAndOrgId(moduleId, orgId)).thenReturn(Optional.of(module));
        when(tournamentRepository.findByIdAndOrgId(tournamentId, orgId)).thenReturn(Optional.of(tournament));
        when(rankGroupRankRepository.findByRankGroupIdAndOrgIdAndIsActiveTrue(rankGroupId, orgId))
            .thenReturn(List.of(RankGroupRank.builder().orgId(orgId).rankGroupId(rankGroupId).rankId(rankId).build()));
        when(roleRepository.findByOrgIdAndNameIgnoreCase(orgId, "COACH"))
            .thenReturn(Optional.of(TournamentRole.builder().id(coachRoleId).orgId(orgId).name("COACH").build()));
        when(roleRepository.findByOrgIdAndNameIgnoreCase(orgId, "ATHLETE"))
            .thenReturn(Optional.of(TournamentRole.builder().id(athleteRoleId).orgId(orgId).name("ATHLETE").build()));
        when(personRoleRepository.findByTournamentIdAndOrgIdAndIsActiveTrue(tournamentId, orgId))
            .thenReturn(List.of(
                PersonRole.builder().orgId(orgId).tournamentId(tournamentId).personId(coachOnlyId).roleId(coachRoleId).build(),
                PersonRole.builder().orgId(orgId).tournamentId(tournamentId).personId(athleteId).roleId(athleteRoleId).build()
            ));
        when(moduleCompetitorRepository.findByModuleIdAndOrgIdAndIsActiveTrue(moduleId, orgId))
            .thenReturn(List.of(
                ModuleCompetitor.builder().orgId(orgId).moduleId(moduleId).personId(athleteId).build(),
                ModuleCompetitor.builder().orgId(orgId).moduleId(moduleId).personId(coachOnlyId).build(),
                ModuleCompetitor.builder().orgId(orgId).moduleId(moduleId).personId(wrongWeightId).build()
            ));
        when(personRepository.findByIdInAndOrgId(List.of(athleteId, coachOnlyId, wrongWeightId), orgId))
            .thenReturn(List.of(athlete, coachOnly, wrongWeight));

        List<Person> result = divisionService.getCompetitorsForDivision(orgId, divisionId);
        assertEquals(1, result.size());
        assertEquals(athleteId, result.get(0).getId());
    }
}
