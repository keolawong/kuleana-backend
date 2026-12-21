package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Handles sport-agnostic division eligibility matching with open-by-default criteria_json,
 * configurable age cutoff strategies, weight/height ranges, optional gender/rank filters,
 * custom attributes, and coach exclusion.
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
    private final RankRepository rankRepository;
    private final TournamentCollectionItemRepository collectionItemRepository;
    private final PersonRoleRepository personRoleRepository;
    private final TournamentRoleRepository roleRepository;

    public record DivisionPreviewResult(
        int matchCount,
        List<Person> competitors
    ) {}

    public record DivisionCountDto(
        UUID divisionId,
        String divisionName,
        int matchCount
    ) {}

    public record EventCoverageSummary(
        UUID moduleId,
        int totalCompetitors,
        int matchedCount,
        int unmatchedCount,
        List<DivisionCountDto> divisionCounts,
        List<Person> unmatchedCompetitors
    ) {}

    public record MatchingContext(
        LocalDate cutoffDate,
        Set<UUID> excludedCoachPersonIds,
        Map<UUID, String> genderLabelsById,
        Map<UUID, String> rankLabelsById,
        Map<UUID, Set<UUID>> rankGroupCache
    ) {}

    public record MatchEvaluation(
        List<Division> matchedDivisions,
        List<String> missingFields,
        String reason
    ) {}

    @Transactional(readOnly = true)
    public MatchingContext buildMatchingContext(UUID orgId, UUID tournamentId) {
        Tournament tournament = tournamentId != null
            ? tournamentRepository.findByIdAndOrgId(tournamentId, orgId).orElse(null)
            : null;
        LocalDate cutoffDate = resolveAgeCutoffDate(tournament);
        Set<UUID> excludedCoachPersonIds = tournamentId != null
            ? resolveCoachOnlyPersonIds(tournamentId, orgId)
            : Set.of();
        Map<UUID, String> genderLabelsById = loadCollectionItemLabels(orgId);
        Map<UUID, String> rankLabelsById = loadRankLabels(orgId);
        return new MatchingContext(cutoffDate, excludedCoachPersonIds, genderLabelsById, rankLabelsById, new HashMap<>());
    }

    @Transactional(readOnly = true)
    public List<Person> loadEligibleModuleCandidates(UUID orgId, TournamentModule module, Set<UUID> excludedCoachPersonIds) {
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
            .sorted(Comparator.comparing(Person::getLastName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Person::getFirstName, String.CASE_INSENSITIVE_ORDER))
            .toList();
    }

    public List<Person> matchCandidatesForDivision(
        UUID orgId,
        Division division,
        List<Person> candidates,
        MatchingContext ctx
    ) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        Set<UUID> allowedRankIds = division.getRankGroupId() == null
            ? Set.of()
            : ctx.rankGroupCache().computeIfAbsent(
                division.getRankGroupId(),
                rgId -> loadAllowedRankIds(rgId, orgId)
            );
        return candidates.stream()
            .filter(p -> matchesDivision(p, division, allowedRankIds, ctx.genderLabelsById(), ctx.rankLabelsById(), ctx.cutoffDate()))
            .toList();
    }

    public MatchEvaluation evaluatePersonAgainstDivisions(
        UUID orgId,
        Person person,
        List<Division> divisions,
        MatchingContext ctx
    ) {
        if (divisions == null || divisions.isEmpty()) {
            return new MatchEvaluation(List.of(), List.of(), "No active divisions configured for this event");
        }
        List<Division> matched = new ArrayList<>();
        for (Division division : divisions) {
            Set<UUID> allowedRankIds = division.getRankGroupId() == null
                ? Set.of()
                : ctx.rankGroupCache().computeIfAbsent(
                    division.getRankGroupId(),
                    rgId -> loadAllowedRankIds(rgId, orgId)
                );
            if (matchesDivision(person, division, allowedRankIds, ctx.genderLabelsById(), ctx.rankLabelsById(), ctx.cutoffDate())) {
                matched.add(division);
            }
        }
        if (matched.size() == 1) {
            return new MatchEvaluation(matched, List.of(), null);
        }
        if (matched.size() > 1) {
            return new MatchEvaluation(matched, List.of(), "Matched " + matched.size() + " divisions");
        }
        List<String> missing = detectMissingFieldsForDivisions(person, divisions, ctx);
        String reason = missing.isEmpty()
            ? "No division matched competitor criteria"
            : "Missing required fields: " + String.join(", ", missing);
        return new MatchEvaluation(List.of(), missing, reason);
    }

    public List<String> detectMissingFieldsForDivisions(
        Person person,
        List<Division> divisions,
        MatchingContext ctx
    ) {
        if (divisions == null || divisions.isEmpty()) {
            return List.of();
        }
        Set<String> missing = new LinkedHashSet<>();
        boolean needsGender = false;
        boolean needsRank = false;
        boolean needsDob = false;
        boolean needsWeight = false;
        boolean needsHeight = false;

        for (Division div : divisions) {
            JsonNode criteria = div.getCriteriaJson();
            if (div.getGenderItemId() != null || (criteria != null && criteria.has("genders")
                    && criteria.get("genders").isArray() && !criteria.get("genders").isEmpty())) {
                needsGender = true;
            }
            if (div.getRankGroupId() != null || (criteria != null && criteria.has("ranks")
                    && criteria.get("ranks").isArray() && !criteria.get("ranks").isEmpty())) {
                needsRank = true;
            }
            if (criteriaInt(criteria, "minAge", div.getMinAge()) != null
                    || criteriaInt(criteria, "maxAge", div.getMaxAge()) != null) {
                needsDob = true;
            }
            if (criteriaDecimal(criteria, "minWeight", div.getMinWeight()) != null
                    || criteriaDecimal(criteria, "maxWeight", div.getMaxWeight()) != null) {
                needsWeight = true;
            }
            if (criteriaDecimal(criteria, "minHeight", div.getMinHeight()) != null
                    || criteriaDecimal(criteria, "maxHeight", div.getMaxHeight()) != null) {
                needsHeight = true;
            }
        }

        if (needsGender && person.getGenderItemId() == null && resolvePersonGenderLabel(person, ctx.genderLabelsById()) == null) {
            missing.add("gender");
        }
        if (needsRank && person.getRankId() == null && resolvePersonRankLabel(person, ctx.rankLabelsById()) == null) {
            missing.add("rank");
        }
        if (needsDob && person.getDateOfBirth() == null) {
            missing.add("dateOfBirth");
        }
        if (needsWeight && person.getWeight() == null) {
            missing.add("weight");
        }
        if (needsHeight && person.getHeight() == null) {
            missing.add("height");
        }
        return new ArrayList<>(missing);
    }

    @Transactional(readOnly = true)
    public List<Person> getCompetitorsForDivision(UUID orgId, UUID divisionId) {
        Division division = divisionRepository.findByIdAndOrgId(divisionId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Division not found"));
        return matchCompetitorsAgainstDivisionSpec(orgId, division.getModuleId(), division);
    }

    @Transactional(readOnly = true)
    public DivisionPreviewResult previewDivisionMatches(UUID orgId, UUID moduleId, Division spec) {
        List<Person> matched = matchCompetitorsAgainstDivisionSpec(orgId, moduleId, spec);
        return new DivisionPreviewResult(matched.size(), matched);
    }

    @Transactional(readOnly = true)
    public EventCoverageSummary getEventCoverageSummary(UUID orgId, UUID moduleId) {
        TournamentModule module = moduleRepository.findByIdAndOrgId(moduleId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Module not found"));

        MatchingContext ctx = buildMatchingContext(orgId, module.getTournamentId());
        List<Person> candidates = loadEligibleModuleCandidates(orgId, module, ctx.excludedCoachPersonIds());
        List<Division> divisions = divisionRepository.findByModuleIdAndOrgIdAndIsActiveTrueOrderByNameAsc(moduleId, orgId);

        if (candidates.isEmpty()) {
            List<DivisionCountDto> emptyCounts = divisions.stream()
                .map(d -> new DivisionCountDto(d.getId(), d.getDisplayName() != null ? d.getDisplayName() : d.getName(), 0))
                .toList();
            return new EventCoverageSummary(moduleId, 0, 0, 0, emptyCounts, List.of());
        }

        Set<UUID> matchedPersonIds = new HashSet<>();
        List<DivisionCountDto> divisionCounts = new ArrayList<>();

        for (Division div : divisions) {
            List<Person> matched = matchCandidatesForDivision(orgId, div, candidates, ctx);
            for (Person p : matched) {
                matchedPersonIds.add(p.getId());
            }
            divisionCounts.add(new DivisionCountDto(
                div.getId(),
                div.getDisplayName() != null ? div.getDisplayName() : div.getName(),
                matched.size()
            ));
        }

        List<Person> unmatched = candidates.stream()
            .filter(p -> !matchedPersonIds.contains(p.getId()))
            .toList();

        return new EventCoverageSummary(
            moduleId,
            candidates.size(),
            matchedPersonIds.size(),
            unmatched.size(),
            divisionCounts,
            unmatched
        );
    }

    public List<Person> matchCompetitorsAgainstDivisionSpec(UUID orgId, UUID moduleId, Division division) {
        TournamentModule module = moduleRepository.findByIdAndOrgId(moduleId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Module not found"));

        MatchingContext ctx = buildMatchingContext(orgId, module.getTournamentId());
        List<Person> candidates = loadEligibleModuleCandidates(orgId, module, ctx.excludedCoachPersonIds());
        return matchCandidatesForDivision(orgId, division, candidates, ctx);
    }

    public boolean matchesDivision(
        Person person,
        Division division,
        Set<UUID> allowedRankIds,
        Map<UUID, String> genderLabelsById,
        Map<UUID, String> rankLabelsById,
        LocalDate cutoffDate
    ) {
        JsonNode criteria = division.getCriteriaJson();

        // 1. Gender filter (optional: null genderItemId & empty criteria.genders = Open)
        if (division.getGenderItemId() != null) {
            if (!Objects.equals(person.getGenderItemId(), division.getGenderItemId())) {
                return false;
            }
        } else if (criteria != null && criteria.has("genders") && criteria.get("genders").isArray()
                && !criteria.get("genders").isEmpty()) {
            Set<String> allowedGenders = extractLowerSet(criteria.get("genders"));
            String personGender = resolvePersonGenderLabel(person, genderLabelsById);
            if (personGender == null || !allowedGenders.contains(personGender.toLowerCase(Locale.ROOT))) {
                return false;
            }
        }

        // 2. Rank filter (optional: null rankGroupId & empty criteria.ranks = Open)
        if (division.getRankGroupId() != null) {
            if (person.getRankId() == null || !allowedRankIds.contains(person.getRankId())) {
                return false;
            }
        } else if (criteria != null && criteria.has("ranks") && criteria.get("ranks").isArray()
                && !criteria.get("ranks").isEmpty()) {
            Set<String> allowedRanks = extractLowerSet(criteria.get("ranks"));
            String personRank = resolvePersonRankLabel(person, rankLabelsById);
            if (personRank == null || !allowedRanks.contains(personRank.toLowerCase(Locale.ROOT))) {
                return false;
            }
        }

        // 3. Age range (criteria overrides or column values)
        Integer minAge = criteriaInt(criteria, "minAge", division.getMinAge());
        Integer maxAge = criteriaInt(criteria, "maxAge", division.getMaxAge());
        if (!matchesAge(person.getDateOfBirth(), cutoffDate, minAge, maxAge)) {
            return false;
        }

        // 4. Weight & Height ranges
        BigDecimal minWeight = criteriaDecimal(criteria, "minWeight", division.getMinWeight());
        BigDecimal maxWeight = criteriaDecimal(criteria, "maxWeight", division.getMaxWeight());
        if (!matchesRange(person.getWeight(), minWeight, maxWeight)) {
            return false;
        }

        BigDecimal minHeight = criteriaDecimal(criteria, "minHeight", division.getMinHeight());
        BigDecimal maxHeight = criteriaDecimal(criteria, "maxHeight", division.getMaxHeight());
        if (!matchesRange(person.getHeight(), minHeight, maxHeight)) {
            return false;
        }

        // 5. Custom attributes filter (optional key-value match against person.customAttributesJson)
        if (criteria != null && criteria.has("customAttributes") && criteria.get("customAttributes").isObject()) {
            JsonNode expectedAttrs = criteria.get("customAttributes");
            JsonNode personAttrs = person.getCustomAttributesJson();
            for (var entry : expectedAttrs.properties()) {
                String key = entry.getKey();
                JsonNode expectedVal = entry.getValue();
                if (expectedVal == null || expectedVal.isNull()) {
                    continue;
                }
                if (personAttrs == null || !personAttrs.has(key) || personAttrs.get(key).isNull()) {
                    return false;
                }
                String actualStr = personAttrs.get(key).asString("").trim();
                if (expectedVal.isArray()) {
                    Set<String> allowed = extractLowerSet(expectedVal);
                    if (!allowed.contains(actualStr.toLowerCase(Locale.ROOT))) {
                        return false;
                    }
                } else {
                    String expectedStr = expectedVal.asString("").trim();
                    if (!expectedStr.isEmpty() && !expectedStr.equalsIgnoreCase(actualStr)) {
                        return false;
                    }
                }
            }
        }

        return true;
    }

    public LocalDate resolveAgeCutoffDate(Tournament tournament) {
        if (tournament == null) {
            return LocalDate.now(ZoneOffset.UTC);
        }
        ZoneId zone = resolveZone(tournament.getEventTimezone());
        LocalDate eventDate = tournament.getStartsAtUtc() != null
            ? tournament.getStartsAtUtc().atZone(zone).toLocalDate()
            : LocalDate.now(zone);

        String strategy = tournament.getAgeCutoffStrategy() != null
            ? tournament.getAgeCutoffStrategy().trim().toUpperCase(Locale.ROOT)
            : "EVENT_START_DATE";

        return switch (strategy) {
            case "DEC_31_EVENT_YEAR" -> LocalDate.of(eventDate.getYear(), 12, 31);
            case "JAN_1_EVENT_YEAR" -> LocalDate.of(eventDate.getYear(), 1, 1);
            case "CUSTOM_DATE" -> tournament.getAgeCutoffDate() != null ? tournament.getAgeCutoffDate() : eventDate;
            default -> eventDate;
        };
    }

    private List<Person> loadEligibleModuleCandidates(UUID orgId, TournamentModule module) {
        return loadEligibleModuleCandidates(orgId, module, resolveCoachOnlyPersonIds(module.getTournamentId(), orgId));
    }

    private Set<UUID> loadAllowedRankIds(UUID rankGroupId, UUID orgId) {
        if (rankGroupId == null) {
            return Set.of();
        }
        return rankGroupRankRepository.findByRankGroupIdAndOrgIdAndIsActiveTrue(rankGroupId, orgId)
            .stream()
            .map(RankGroupRank::getRankId)
            .collect(Collectors.toSet());
    }

    private Map<UUID, String> loadCollectionItemLabels(UUID orgId) {
        if (collectionItemRepository == null) {
            return Map.of();
        }
        return collectionItemRepository.findByOrgIdAndIsActiveTrue(orgId).stream()
            .collect(Collectors.toMap(
                TournamentCollectionItem::getId,
                item -> item.getDisplayText() != null ? item.getDisplayText() : item.getValueText(),
                (a, b) -> a
            ));
    }

    private Map<UUID, String> loadRankLabels(UUID orgId) {
        if (rankRepository == null) {
            return Map.of();
        }
        return rankRepository.findByOrgIdAndIsActiveTrueOrderByDisplayOrderAsc(orgId).stream()
            .collect(Collectors.toMap(
                Rank::getId,
                r -> r.getDisplayText() != null ? r.getDisplayText() : r.getValueText(),
                (a, b) -> a
            ));
    }

    private static String resolvePersonGenderLabel(Person person, Map<UUID, String> genderLabelsById) {
        if (person.getGenderItemId() != null) {
            String label = genderLabelsById.get(person.getGenderItemId());
            if (label != null && !label.isBlank()) {
                return label.trim();
            }
        }
        JsonNode attrs = person.getCustomAttributesJson();
        if (attrs != null && attrs.hasNonNull("gender")) {
            String val = attrs.get("gender").asString("").trim();
            if (!val.isEmpty()) return val;
        }
        return null;
    }

    private static String resolvePersonRankLabel(Person person, Map<UUID, String> rankLabelsById) {
        if (person.getRankId() != null) {
            String label = rankLabelsById.get(person.getRankId());
            if (label != null && !label.isBlank()) {
                return label.trim();
            }
        }
        JsonNode attrs = person.getCustomAttributesJson();
        if (attrs != null && attrs.hasNonNull("rank")) {
            String val = attrs.get("rank").asString("").trim();
            if (!val.isEmpty()) return val;
        }
        return null;
    }

    private static Set<String> extractLowerSet(JsonNode arrayNode) {
        Set<String> set = new HashSet<>();
        for (JsonNode n : arrayNode) {
            if (n != null && !n.isNull()) {
                String s = n.asString("").trim();
                if (!s.isEmpty()) {
                    set.add(s.toLowerCase(Locale.ROOT));
                }
            }
        }
        return set;
    }

    private static Integer criteriaInt(JsonNode criteria, String key, Integer fallback) {
        if (criteria != null && criteria.hasNonNull(key) && criteria.get(key).isNumber()) {
            return criteria.get(key).asInt();
        }
        return fallback;
    }

    private static BigDecimal criteriaDecimal(JsonNode criteria, String key, BigDecimal fallback) {
        if (criteria != null && criteria.hasNonNull(key)) {
            try {
                return new BigDecimal(criteria.get(key).asString(""));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static ZoneId resolveZone(String tz) {
        if (tz != null && !tz.isBlank()) {
            try {
                return ZoneId.of(tz.trim());
            } catch (Exception ignored) {
                return ZoneOffset.UTC;
            }
        }
        return ZoneOffset.UTC;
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

    static boolean matchesAge(LocalDate dob, LocalDate cutoffDate, Integer minAge, Integer maxAge) {
        if (minAge == null && maxAge == null) {
            return true;
        }
        if (dob == null) {
            return false;
        }
        int age = Period.between(dob, cutoffDate).getYears();
        if (minAge != null && age < minAge) {
            return false;
        }
        return maxAge == null || age <= maxAge;
    }

    static boolean matchesRange(Double value, BigDecimal min, BigDecimal max) {
        if (min == null && max == null) {
            return true;
        }
        if (value == null) {
            return false;
        }
        BigDecimal actual = BigDecimal.valueOf(value);
        if (min != null && actual.compareTo(min) < 0) {
            return false;
        }
        return max == null || actual.compareTo(max) <= 0;
    }
}
