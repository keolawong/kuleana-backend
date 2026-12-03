package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Handles division eligibility matching using Ringside's Dec 31 competition age rule,
 * weight/height ranges, gender, rank group membership, and coach exclusion.
 */
@Service
@RequiredArgsConstructor
public class DivisionService {

    private final DivisionRepository divisionRepository;
    private final TournamentModuleRepository moduleRepository;
    private final TournamentRepository tournamentRepository;
    private final ModuleCompetitorRepository moduleCompetitorRepository;
    private final PersonRepository personRepository;
    private final RankGroupRankRepository rankGroupRankRepository;
    private final PersonRoleRepository personRoleRepository;
    private final TournamentRoleRepository roleRepository;

    @Transactional(readOnly = true)
    public List<Person> getCompetitorsForDivision(UUID orgId, UUID divisionId) {
        Division division = divisionRepository.findByIdAndOrgId(divisionId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Division not found"));

        TournamentModule module = moduleRepository.findByIdAndOrgId(division.getModuleId(), orgId)
            .orElseThrow(() -> new IllegalArgumentException("Module not found"));

        int competitionYear = resolveCompetitionYear(module.getTournamentId(), orgId);
        LocalDate dec31Cutoff = LocalDate.of(competitionYear, 12, 31);

        Set<UUID> allowedRankIds = rankGroupRankRepository
            .findByRankGroupIdAndOrgIdAndIsActiveTrue(division.getRankGroupId(), orgId)
            .stream()
            .map(RankGroupRank::getRankId)
            .collect(Collectors.toSet());

        Set<UUID> excludedCoachPersonIds = resolveCoachOnlyPersonIds(module.getTournamentId(), orgId);

        List<UUID> registeredPersonIds = moduleCompetitorRepository
            .findByModuleIdAndOrgIdAndIsActiveTrue(module.getId(), orgId)
            .stream()
            .map(ModuleCompetitor::getPersonId)
            .toList();

        if (registeredPersonIds.isEmpty()) {
            return List.of();
        }

        return personRepository.findByIdInAndOrgId(registeredPersonIds, orgId).stream()
            .filter(Person::isActive)
            .filter(p -> !excludedCoachPersonIds.contains(p.getId()))
            .filter(p -> Objects.equals(p.getGenderItemId(), division.getGenderItemId()))
            .filter(p -> p.getRankId() != null && allowedRankIds.contains(p.getRankId()))
            .filter(p -> matchesAge(p.getDateOfBirth(), dec31Cutoff, division.getMinAge(), division.getMaxAge()))
            .filter(p -> matchesRange(p.getWeight(), division.getMinWeight(), division.getMaxWeight()))
            .filter(p -> matchesRange(p.getHeight(), division.getMinHeight(), division.getMaxHeight()))
            .sorted(Comparator.comparing(Person::getLastName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Person::getFirstName, String.CASE_INSENSITIVE_ORDER))
            .toList();
    }

    private int resolveCompetitionYear(UUID tournamentId, UUID orgId) {
        return tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .map(Tournament::getStartsAtUtc)
            .map(inst -> inst.atZone(ZoneOffset.UTC).getYear())
            .orElseGet(() -> LocalDate.now(ZoneOffset.UTC).getYear());
    }

    private Set<UUID> resolveCoachOnlyPersonIds(UUID tournamentId, UUID orgId) {
        Optional<TournamentRole> coachRoleOpt = roleRepository.findByOrgIdAndNameIgnoreCase(orgId, "COACH");
        if (coachRoleOpt.isEmpty()) {
            return Set.of();
        }
        UUID coachRoleId = coachRoleOpt.get().getId();
        UUID athleteRoleId = roleRepository.findByOrgIdAndNameIgnoreCase(orgId, "ATHLETE")
            .map(TournamentRole::getId)
            .orElse(null);

        List<PersonRole> activeRoles = personRoleRepository.findByTournamentIdAndOrgIdAndIsActiveTrue(tournamentId, orgId);
        Set<UUID> coaches = activeRoles.stream()
            .filter(pr -> Objects.equals(pr.getRoleId(), coachRoleId))
            .map(PersonRole::getPersonId)
            .collect(Collectors.toSet());
        if (athleteRoleId != null) {
            Set<UUID> athletes = activeRoles.stream()
                .filter(pr -> Objects.equals(pr.getRoleId(), athleteRoleId))
                .map(PersonRole::getPersonId)
                .collect(Collectors.toSet());
            coaches.removeAll(athletes);
        }
        return coaches;
    }

    static boolean matchesAge(LocalDate dob, LocalDate dec31Cutoff, Integer minAge, Integer maxAge) {
        if (minAge == null && maxAge == null) {
            return true;
        }
        if (dob == null) {
            return false;
        }
        int age = Period.between(dob, dec31Cutoff).getYears();
        if (minAge != null && age < minAge) {
            return false;
        }
        return maxAge == null || age <= maxAge;
    }

    static boolean matchesRange(Double value, BigDecimal min, BigDecimal max) {
        if (min == null && max == null) {
            return true;
        }
        BigDecimal actual = value == null ? BigDecimal.ZERO : BigDecimal.valueOf(value);
        if (min != null && actual.compareTo(min) < 0) {
            return false;
        }
        return max == null || actual.compareTo(max) <= 0;
    }
}
