package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.model.EventRules;
import com.kahua.tournament.repository.*;
import com.kahua.tournament.service.progression.*;
import com.kahua.tournament.service.progression.ProgressionModels.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Unified bracket generation, O(N log N) School->City->State->Random seeding,
 * Round-1 slot swapping, competitor reassignment, and live auto-reseeding with audit snapshots.
 */
@Service
@RequiredArgsConstructor
public class BracketService {

    private final DivisionRunRepository divisionRunRepository;
    private final DivisionRepository divisionRepository;
    private final TournamentModuleRepository moduleRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final MatchOrHeatRepository matchOrHeatRepository;
    private final PersonRepository personRepository;
    private final SchoolRepository schoolRepository;
    private final EventConfigRepository eventConfigRepository;
    private final TournamentRepository tournamentRepository;
    private final BracketResultRepository bracketResultRepository;
    private final DivisionService divisionService;
    private final BracketSeedingEngine bracketSeedingEngine;
    private final EffectiveRulesResolver effectiveRulesResolver;
    private final BracketAuditLogRepository bracketAuditLogRepository;
    private final PendingRosterChangeRepository pendingRosterChangeRepository;
    private final DivisionAssignmentRepository divisionAssignmentRepository;
    private final TournamentSseService sseService;
    private final TrackerEventClient trackerEventClient;
    private final ObjectMapper objectMapper;

    @Transactional
    public List<DivisionRun> generateForTournament(UUID orgId, UUID tournamentId, boolean recreate) {
        List<TournamentModule> modules = moduleRepository
            .findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(tournamentId, orgId);
        if (modules.isEmpty()) {
            return List.of();
        }
        Map<UUID, School> schoolMap = loadSchoolMap(orgId);
        DivisionService.MatchingContext ctx = divisionService.buildMatchingContext(orgId, tournamentId);
        List<DivisionRun> created = new ArrayList<>();
        for (TournamentModule module : modules) {
            created.addAll(generateForModuleInternal(orgId, module, recreate, schoolMap, ctx));
        }
        return created;
    }

    @Transactional
    public List<DivisionRun> generateForModule(UUID orgId, UUID moduleId, boolean recreate) {
        TournamentModule module = moduleRepository.findByIdAndOrgId(moduleId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Module not found"));
        Map<UUID, School> schoolMap = loadSchoolMap(orgId);
        DivisionService.MatchingContext ctx = divisionService.buildMatchingContext(orgId, module.getTournamentId());
        return generateForModuleInternal(orgId, module, recreate, schoolMap, ctx);
    }

    private List<DivisionRun> generateForModuleInternal(
        UUID orgId,
        TournamentModule module,
        boolean recreate,
        Map<UUID, School> schoolMap,
        DivisionService.MatchingContext ctx
    ) {
        List<Division> divisions = divisionRepository.findByModuleIdAndOrgIdAndIsActiveTrueOrderByNameAsc(module.getId(), orgId);
        if (divisions.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<Person>> assignedByDivision = loadAssignedPersonsByDivision(orgId, module.getTournamentId(), module.getId());
        List<UUID> divisionIds = divisions.stream().map(Division::getId).toList();
        Map<UUID, List<DivisionRun>> existingByDivision = divisionRunRepository
            .findByTournamentIdAndDivisionIdInAndOrgIdAndIsActiveTrue(module.getTournamentId(), divisionIds, orgId)
            .stream()
            .filter(r -> r.getDivisionId() != null)
            .collect(Collectors.groupingBy(DivisionRun::getDivisionId));

        List<DivisionRun> created = new ArrayList<>();
        for (Division division : divisions) {
            DivisionRun run = generateForDivisionInternal(
                orgId,
                module,
                division,
                existingByDivision.getOrDefault(division.getId(), List.of()),
                assignedByDivision.getOrDefault(division.getId(), List.of()),
                recreate,
                schoolMap
            );
            if (run != null) {
                created.add(run);
            }
        }
        return created;
    }

    @Transactional
    public DivisionRun generateForDivision(UUID orgId, UUID divisionId, boolean recreate) {
        Division division = divisionRepository.findByIdAndOrgId(divisionId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Division not found"));
        TournamentModule module = moduleRepository.findByIdAndOrgId(division.getModuleId(), orgId)
            .orElseThrow(() -> new IllegalArgumentException("Module not found"));

        List<DivisionRun> existing = divisionRunRepository.findByDivisionIdAndOrgIdAndIsActiveTrue(divisionId, orgId);
        if (!existing.isEmpty() && !recreate) {
            return existing.get(0);
        }

        Map<UUID, School> schoolMap = loadSchoolMap(orgId);
        Map<UUID, List<Person>> assignedByDivision = loadAssignedPersonsByDivision(orgId, module.getTournamentId(), module.getId());
        return generateForDivisionInternal(
            orgId,
            module,
            division,
            existing,
            assignedByDivision.getOrDefault(division.getId(), List.of()),
            recreate,
            schoolMap
        );
    }

    private DivisionRun generateForDivisionInternal(
        UUID orgId,
        TournamentModule module,
        Division division,
        List<DivisionRun> existing,
        List<Person> competitors,
        boolean recreate,
        Map<UUID, School> schoolMap
    ) {
        if (!existing.isEmpty()) {
            if (!recreate) {
                return existing.get(0);
            }
            deactivateBrackets(orgId, existing);
        }

        if (competitors == null || competitors.isEmpty()) {
            return null;
        }

        String name = division.getDisplayName() != null ? division.getDisplayName() : division.getName();
        DivisionRun bracket = divisionRunRepository.save(DivisionRun.builder()
            .orgId(orgId)
            .tournamentId(module.getTournamentId())
            .eventConfigId(module.getEventConfigId())
            .divisionId(division.getId())
            .name(name)
            .displayName(name)
            .bracketType(module.getBracketType() != null ? module.getBracketType() : "SINGLE_ELIMINATION")
            .status("QUEUED")
            .isExhibition(false)
            .isActive(true)
            .build());

        seedAndPopulateBracket(orgId, bracket, competitors, schoolMap);
        trackerEventClient.emitBracketHop(
            orgId, division.getId(), bracket.getId(), "GENERATED", "START", bracket.getStatus(),
            null, "SYSTEM", List.of("SYSTEM"),
            "BRACKET_GENERATED", "Bracket generated",
            "init:" + bracket.getId(),
            null, Map.of("bracketId", bracket.getId().toString(), "divisionId", division.getId().toString(), "bracketType", bracket.getBracketType(), "competitorCount", competitors.size())
        );
        return bracket;
    }

    private Map<UUID, List<Person>> loadAssignedPersonsByDivision(UUID orgId, UUID tournamentId, UUID moduleId) {
        List<DivisionAssignment> assignments = divisionAssignmentRepository
            .findByOrgIdAndTournamentIdAndModuleId(orgId, tournamentId, moduleId)
            .stream()
            .filter(a -> a.getDivisionId() != null
                && (DivisionAssignment.STATUS_ASSIGNED.equals(a.getStatus())
                    || DivisionAssignment.STATUS_MANUAL_OVERRIDE.equals(a.getStatus())))
            .toList();
        if (assignments.isEmpty()) {
            return Map.of();
        }
        List<UUID> personIds = assignments.stream().map(DivisionAssignment::getPersonId).distinct().toList();
        Map<UUID, Person> personMap = personRepository.findByIdInAndOrgId(personIds, orgId).stream()
            .filter(Person::isActive)
            .collect(Collectors.toMap(Person::getId, Function.identity(), (a, b) -> a));

        Map<UUID, List<Person>> byDivision = new HashMap<>();
        for (DivisionAssignment a : assignments) {
            Person p = personMap.get(a.getPersonId());
            if (p != null) {
                byDivision.computeIfAbsent(a.getDivisionId(), k -> new ArrayList<>()).add(p);
            }
        }
        byDivision.values().forEach(list -> list.sort(
            Comparator.comparing(Person::getLastName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                .thenComparing(Person::getFirstName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
        ));
        return byDivision;
    }

    /**
     * Automatically creates or incrementally syncs QUEUED brackets whenever divisions are
     * created, bulk-created, or updated — removing the need for a manual full generation pass.
     * Never mutates brackets that have already started (non-QUEUED).
     */
    @Transactional
    public List<DivisionRun> syncBracketsForDivisions(UUID orgId, List<Division> divisions) {
        if (divisions == null || divisions.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<Division>> byModule = divisions.stream()
            .filter(d -> d.getModuleId() != null)
            .collect(Collectors.groupingBy(Division::getModuleId, LinkedHashMap::new, Collectors.toList()));
        if (byModule.isEmpty()) {
            return List.of();
        }

        Map<UUID, School> schoolMap = loadSchoolMap(orgId);
        Map<UUID, DivisionService.MatchingContext> ctxByTournament = new HashMap<>();
        List<DivisionRun> synced = new ArrayList<>();

        for (Map.Entry<UUID, List<Division>> entry : byModule.entrySet()) {
            TournamentModule module = moduleRepository.findByIdAndOrgId(entry.getKey(), orgId).orElse(null);
            if (module == null) {
                continue;
            }
            UUID tournamentId = module.getTournamentId();
            Map<UUID, List<Person>> assignedByDivision = loadAssignedPersonsByDivision(orgId, tournamentId, module.getId());
            List<UUID> divIds = entry.getValue().stream().map(Division::getId).filter(Objects::nonNull).toList();
            Map<UUID, List<DivisionRun>> existingByDiv = divIds.isEmpty()
                ? Map.of()
                : divisionRunRepository
                    .findByTournamentIdAndDivisionIdInAndOrgIdAndIsActiveTrue(tournamentId, divIds, orgId)
                    .stream()
                    .filter(r -> r.getDivisionId() != null)
                    .collect(Collectors.groupingBy(DivisionRun::getDivisionId));

            Set<UUID> newlyMatchedPersonIds = new HashSet<>();

            for (Division div : entry.getValue()) {
                List<DivisionRun> existing = existingByDiv.getOrDefault(div.getId(), List.of());
                if (!div.isActive()) {
                    List<DivisionRun> queuedToCancel = existing.stream()
                        .filter(r -> "QUEUED".equalsIgnoreCase(r.getStatus()))
                        .toList();
                    if (!queuedToCancel.isEmpty()) {
                        deactivateBrackets(orgId, queuedToCancel);
                    }
                    continue;
                }

                List<Person> matched = assignedByDivision.getOrDefault(div.getId(), List.of());
                for (Person p : matched) {
                    newlyMatchedPersonIds.add(p.getId());
                }

                if (existing.isEmpty()) {
                    if (!matched.isEmpty()) {
                        String name = div.getDisplayName() != null ? div.getDisplayName() : div.getName();
                        DivisionRun bracket = divisionRunRepository.save(DivisionRun.builder()
                            .orgId(orgId)
                            .tournamentId(tournamentId)
                            .eventConfigId(module.getEventConfigId())
                            .divisionId(div.getId())
                            .name(name)
                            .displayName(name)
                            .bracketType(module.getBracketType() != null ? module.getBracketType() : "SINGLE_ELIMINATION")
                            .status("QUEUED")
                            .isExhibition(false)
                            .isActive(true)
                            .build());
                        seedAndPopulateBracket(orgId, bracket, matched, schoolMap);
                        synced.add(bracket);
                    }
                } else {
                    for (DivisionRun run : existing) {
                        if (!"QUEUED".equalsIgnoreCase(run.getStatus())) {
                            continue;
                        }
                        if (matched.isEmpty()) {
                            deactivateBrackets(orgId, List.of(run));
                            continue;
                        }
                        Set<UUID> existingPersonIds = competitorEntryRepository
                            .findByDivisionRunIdOrderBySeedAsc(run.getId())
                            .stream()
                            .map(CompetitorEntry::getPersonId)
                            .filter(Objects::nonNull)
                            .collect(Collectors.toSet());
                        Set<UUID> matchedIds = matched.stream().map(Person::getId).collect(Collectors.toSet());
                        String divName = div.getDisplayName() != null ? div.getDisplayName() : div.getName();
                        boolean nameChanged = !Objects.equals(run.getDisplayName(), divName);
                        if (!existingPersonIds.equals(matchedIds) || nameChanged) {
                            run.setName(divName);
                            run.setDisplayName(divName);
                            run.setUpdatedAtUtc(Instant.now());
                            divisionRunRepository.save(run);
                            if (!existingPersonIds.equals(matchedIds)) {
                                matchOrHeatRepository.deleteByDivisionRunIdAndOrgId(run.getId(), orgId);
                                competitorEntryRepository.deleteByDivisionRunIdAndOrgId(run.getId(), orgId);
                                seedAndPopulateBracket(orgId, run, matched, schoolMap);
                            }
                            synced.add(run);
                        }
                    }
                }
            }

            if (!newlyMatchedPersonIds.isEmpty()) {
                List<PendingRosterChange> unmatchedPending = pendingRosterChangeRepository
                    .findByTournamentIdAndChangeTypeAndStatusOrderByCreatedAtUtcDesc(
                        tournamentId, "UNMATCHED_COMPETITOR", "PENDING");
                List<PendingRosterChange> toResolve = new ArrayList<>();
                Instant now = Instant.now();
                for (PendingRosterChange prc : unmatchedPending) {
                    if (Objects.equals(prc.getModuleId(), module.getId())
                        && prc.getPersonId() != null
                        && newlyMatchedPersonIds.contains(prc.getPersonId())) {
                        prc.setStatus("RESOLVED");
                        prc.setResolutionNotes("Auto-slotted when division created/updated");
                        prc.setResolvedAtUtc(now);
                        toResolve.add(prc);
                    }
                }
                if (!toResolve.isEmpty()) {
                    pendingRosterChangeRepository.saveAll(toResolve);
                }
            }
        }
        return synced;
    }

    private Map<UUID, School> loadSchoolMap(UUID orgId) {
        return schoolRepository.findByOrgIdOrderByNameAsc(orgId).stream()
            .collect(Collectors.toMap(School::getId, Function.identity(), (a, b) -> a));
    }

    @Transactional
    public DivisionRun combineDivisions(UUID orgId, List<UUID> divisionIds, boolean recreate) {
        if (divisionIds == null || divisionIds.size() < 2) {
            throw new IllegalArgumentException("At least two divisions are required to combine");
        }
        List<Division> divisions = divisionIds.stream()
            .map(id -> divisionRepository.findByIdAndOrgId(id, orgId)
                .orElseThrow(() -> new IllegalArgumentException("Division not found: " + id)))
            .toList();

        Division primary = divisions.get(0);
        TournamentModule primaryModule = moduleRepository.findByIdAndOrgId(primary.getModuleId(), orgId)
            .orElseThrow(() -> new IllegalArgumentException("Module not found"));

        List<DivisionRun> existing = divisionRunRepository
            .findByTournamentIdAndDivisionIdInAndOrgIdAndIsActiveTrue(primaryModule.getTournamentId(), divisionIds, orgId);
        if (!existing.isEmpty()) {
            if (!recreate) {
                throw new IllegalStateException("Active brackets already exist for selected divisions; pass recreate=true to replace");
            }
            deactivateBrackets(orgId, existing);
        }

        Map<UUID, Person> uniqueCompetitors = new LinkedHashMap<>();
        for (Division d : divisions) {
            for (Person p : divisionService.getCompetitorsForDivision(orgId, d.getId())) {
                uniqueCompetitors.putIfAbsent(p.getId(), p);
            }
        }
        if (uniqueCompetitors.isEmpty()) {
            throw new IllegalArgumentException("No matching competitors found in selected divisions");
        }

        String combinedName = divisions.stream()
            .map(d -> d.getDisplayName() != null ? d.getDisplayName() : d.getName())
            .collect(Collectors.joining(" + "));

        DivisionRun bracket = divisionRunRepository.save(DivisionRun.builder()
            .orgId(orgId)
            .tournamentId(primaryModule.getTournamentId())
            .eventConfigId(primaryModule.getEventConfigId())
            .divisionId(primary.getId())
            .name(combinedName)
            .displayName(combinedName)
            .bracketType(primaryModule.getBracketType() != null ? primaryModule.getBracketType() : "SINGLE_ELIMINATION")
            .status("QUEUED")
            .isExhibition(false)
            .isActive(true)
            .build());

        seedAndPopulateBracket(orgId, bracket, new ArrayList<>(uniqueCompetitors.values()));
        trackerEventClient.emitBracketHop(
            orgId, primary.getId(), bracket.getId(), "MODIFIED", "ADVANCE", bracket.getStatus(),
            null, "USER", List.of("ADMIN"),
            "BRACKET_COMBINED", "Divisions combined into bracket",
            "combine:" + bracket.getId(),
            null, Map.of("bracketId", bracket.getId().toString(), "divisionCount", divisions.size(), "competitorCount", uniqueCompetitors.size())
        );
        return bracket;
    }

    @Transactional
    public DivisionRun createCustomBracket(
        UUID orgId,
        UUID tournamentId,
        UUID moduleId,
        List<UUID> competitorPersonIds,
        String bracketType,
        boolean isExhibition,
        String customName
    ) {
        if (competitorPersonIds == null || competitorPersonIds.isEmpty()) {
            throw new IllegalArgumentException("At least one competitor is required");
        }
        TournamentModule module = moduleId != null
            ? moduleRepository.findByIdAndOrgId(moduleId, orgId).orElseThrow(() -> new IllegalArgumentException("Module not found"))
            : null;

        Map<UUID, Person> personMap = personRepository.findByIdInAndOrgId(competitorPersonIds, orgId).stream()
            .collect(Collectors.toMap(Person::getId, Function.identity()));
        List<Person> ordered = competitorPersonIds.stream()
            .map(personMap::get)
            .filter(Objects::nonNull)
            .toList();

        String baseName = (customName != null && !customName.isBlank())
            ? customName.trim()
            : (module != null ? (module.getDisplayName() != null ? module.getDisplayName() : module.getName()) + " Custom" : "Custom Bracket");
        if (isExhibition && !baseName.toLowerCase().contains("exhibition")) {
            baseName = baseName + " (Exhibition)";
        }

        String effectiveType = bracketType != null && !bracketType.isBlank()
            ? bracketType
            : (module != null && module.getBracketType() != null ? module.getBracketType() : "SINGLE_ELIMINATION");

        DivisionRun bracket = divisionRunRepository.save(DivisionRun.builder()
            .orgId(orgId)
            .tournamentId(tournamentId)
            .eventConfigId(module != null ? module.getEventConfigId() : null)
            .name(baseName)
            .displayName(baseName)
            .bracketType(effectiveType)
            .status("QUEUED")
            .isExhibition(isExhibition)
            .isActive(true)
            .build());

        populateBracketEntriesAndMatches(orgId, bracket, ordered, buildOrderedRound1Slots(ordered));
        trackerEventClient.emitBracketHop(
            orgId, bracket.getId(), bracket.getId(), "GENERATED", "START", bracket.getStatus(),
            null, "USER", List.of("ADMIN"),
            "CUSTOM_BRACKET_CREATED", "Custom bracket created",
            "custom:" + bracket.getId(),
            null, Map.of("bracketId", bracket.getId().toString(), "bracketType", bracket.getBracketType(), "isExhibition", isExhibition, "competitorCount", ordered.size())
        );
        return bracket;
    }

    @Transactional
    public List<DivisionRun> splitBracketIntoPools(
        UUID orgId,
        UUID divisionRunId,
        int numPools,
        List<List<UUID>> customPools
    ) {
        DivisionRun original = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Bracket not found"));

        List<CompetitorEntry> entries = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(divisionRunId);
        List<UUID> personIds = entries.stream()
            .map(CompetitorEntry::getPersonId)
            .filter(Objects::nonNull)
            .toList();
        if (personIds.size() < 2) {
            throw new IllegalArgumentException("At least two competitors are required to split a bracket");
        }

        Map<UUID, Person> personMap = personRepository.findByIdInAndOrgId(personIds, orgId).stream()
            .collect(Collectors.toMap(Person::getId, Function.identity()));

        List<List<Person>> pools = new ArrayList<>();
        if (customPools != null && !customPools.isEmpty()) {
            for (List<UUID> poolIds : customPools) {
                List<Person> poolPersons = poolIds.stream().map(personMap::get).filter(Objects::nonNull).toList();
                if (!poolPersons.isEmpty()) {
                    pools.add(poolPersons);
                }
            }
        } else {
            int effectivePools = Math.max(2, Math.min(numPools, personIds.size()));
            for (int i = 0; i < effectivePools; i++) {
                pools.add(new ArrayList<>());
            }
            for (int i = 0; i < personIds.size(); i++) {
                Person p = personMap.get(personIds.get(i));
                if (p != null) {
                    pools.get(i % effectivePools).add(p);
                }
            }
        }

        deactivateBrackets(orgId, List.of(original));

        List<DivisionRun> createdPools = new ArrayList<>();
        String baseName = original.getDisplayName() != null ? original.getDisplayName() : original.getName();
        for (int i = 0; i < pools.size(); i++) {
            char poolLetter = (char) ('A' + i);
            String poolName = baseName + " - Pool " + poolLetter;
            DivisionRun poolRun = divisionRunRepository.save(DivisionRun.builder()
                .orgId(orgId)
                .tournamentId(original.getTournamentId())
                .eventConfigId(original.getEventConfigId())
                .divisionId(original.getDivisionId())
                .name(poolName)
                .displayName(poolName)
                .bracketType(original.getBracketType())
                .status("QUEUED")
                .isExhibition(original.isExhibition())
                .isActive(true)
                .build());
            seedAndPopulateBracket(orgId, poolRun, pools.get(i));
            createdPools.add(poolRun);
        }
        UUID origDivId = original.getDivisionId() != null ? original.getDivisionId() : original.getId();
        trackerEventClient.emitBracketHop(
            orgId, origDivId, original.getId(), "MODIFIED", "ADVANCE", original.getStatus(),
            null, "USER", List.of("ADMIN"),
            "BRACKET_SPLIT", "Bracket split into pools",
            "split:" + original.getId() + ":" + createdPools.size(),
            null, Map.of("bracketId", original.getId().toString(), "poolCount", createdPools.size())
        );
        return createdPools;
    }

    @Transactional
    public DivisionRun reseedBracket(UUID orgId, UUID divisionRunId, List<UUID> orderedPersonIds) {
        DivisionRun bracket = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Bracket not found"));

        Map<UUID, Person> personMap = personRepository.findByIdInAndOrgId(orderedPersonIds, orgId).stream()
            .collect(Collectors.toMap(Person::getId, Function.identity()));
        List<Person> ordered = orderedPersonIds.stream()
            .map(personMap::get)
            .filter(Objects::nonNull)
            .toList();

        matchOrHeatRepository.deleteByDivisionRunIdAndOrgId(divisionRunId, orgId);
        competitorEntryRepository.deleteByDivisionRunIdAndOrgId(divisionRunId, orgId);

        populateBracketEntriesAndMatches(orgId, bracket, ordered, buildOrderedRound1Slots(ordered));
        bracket.setUpdatedAtUtc(Instant.now());
        DivisionRun saved = divisionRunRepository.save(bracket);
        UUID divId = saved.getDivisionId() != null ? saved.getDivisionId() : saved.getId();
        trackerEventClient.emitBracketHop(
            orgId, divId, saved.getId(), "MODIFIED", "ADVANCE", saved.getStatus(),
            null, "USER", List.of("ADMIN"),
            "BRACKET_RESEEDED", "Bracket reseeded",
            "reseed:" + saved.getUpdatedAtUtc().toEpochMilli(),
            null, Map.of("bracketId", saved.getId().toString(), "competitorCount", ordered.size())
        );
        return saved;
    }

    @Transactional
    public List<MatchOrHeat> ensureMatchesForDivisionRun(UUID orgId, UUID divisionRunId) {
        DivisionRun bracket = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Bracket not found"));
        List<MatchOrHeat> existing = matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(divisionRunId);
        if (existing.isEmpty()) {
            List<CompetitorEntry> entries = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(divisionRunId);
            if (entries.size() < 2) {
                return List.of();
            }
            List<UUID> personIds = entries.stream().map(CompetitorEntry::getPersonId).filter(Objects::nonNull).toList();
            Map<UUID, Person> personMap = personRepository.findByIdInAndOrgId(personIds, orgId).stream()
                .collect(Collectors.toMap(Person::getId, Function.identity()));
            List<Person> ordered = personIds.stream().map(personMap::get).filter(Objects::nonNull).toList();
            if (ordered.size() < 2) {
                return List.of();
            }
            matchOrHeatRepository.deleteByDivisionRunIdAndOrgId(divisionRunId, orgId);
            competitorEntryRepository.deleteByDivisionRunIdAndOrgId(divisionRunId, orgId);
            seedAndPopulateBracket(orgId, bracket, ordered);
            return matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(divisionRunId);
        }

        boolean normalized = false;
        for (MatchOrHeat m : existing) {
            if (MatchParticipantsHelper.normalizeMatch(m, objectMapper)) {
                matchOrHeatRepository.save(m);
                normalized = true;
            }
        }
        return normalized
            ? matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(divisionRunId)
            : existing;
    }

    @Transactional
    public Map<String, Object> swapRound1Slots(
        UUID orgId,
        UUID divisionRunId,
        UUID match1Id,
        int side1,
        UUID match2Id,
        int side2,
        UUID actorUserId
    ) {
        DivisionRun bracket = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bracket not found"));
        if (!"QUEUED".equalsIgnoreCase(bracket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Cannot swap bracket slots once bracket status is " + bracket.getStatus());
        }
        if ((side1 != 1 && side1 != 2) || (side2 != 1 && side2 != 2)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Side must be 1 or 2");
        }

        MatchOrHeat m1 = matchOrHeatRepository.findByIdAndOrgId(match1Id, orgId)
            .filter(m -> m.getDivisionRunId().equals(divisionRunId) && m.getRoundNumber() == 1)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Match 1 must be a Round-1 match in this bracket"));
        MatchOrHeat m2 = matchOrHeatRepository.findByIdAndOrgId(match2Id, orgId)
            .filter(m -> m.getDivisionRunId().equals(divisionRunId) && m.getRoundNumber() == 1)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Match 2 must be a Round-1 match in this bracket"));

        UUID p1 = side1 == 1 ? m1.getCompetitor1PersonId() : m1.getCompetitor2PersonId();
        UUID p2 = side2 == 1 ? m2.getCompetitor1PersonId() : m2.getCompetitor2PersonId();

        // Check resulting pairings so we never create a BYE vs BYE match
        UUID m1NewC1 = side1 == 1 ? (m1.getId().equals(m2.getId()) && side2 == 1 ? p1 : p2) : m1.getCompetitor1PersonId();
        UUID m1NewC2 = side1 == 2 ? (m1.getId().equals(m2.getId()) && side2 == 2 ? p1 : p2) : m1.getCompetitor2PersonId();
        if (m1.getId().equals(m2.getId())) {
            m1NewC1 = side1 == 1 ? p2 : (side2 == 1 ? p1 : m1.getCompetitor1PersonId());
            m1NewC2 = side1 == 2 ? p2 : (side2 == 2 ? p1 : m1.getCompetitor2PersonId());
        }
        if (m1NewC1 == null && m1NewC2 == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Swap would create an invalid BYE vs BYE match");
        }
        if (!m1.getId().equals(m2.getId())) {
            UUID m2NewC1 = side2 == 1 ? p1 : m2.getCompetitor1PersonId();
            UUID m2NewC2 = side2 == 2 ? p1 : m2.getCompetitor2PersonId();
            if (m2NewC1 == null && m2NewC2 == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Swap would create an invalid BYE vs BYE match");
            }
        }

        JsonNode beforeSnapshot = captureBracketSnapshot(divisionRunId);
        boolean wasCustomized = bracket.isCustomized();

        Set<UUID> pids = new HashSet<>();
        if (m1NewC1 != null) pids.add(m1NewC1);
        if (m1NewC2 != null) pids.add(m1NewC2);
        if (!m1.getId().equals(m2.getId())) {
            if (side2 == 1 && p1 != null) pids.add(p1);
            if (side2 == 2 && p1 != null) pids.add(p1);
            if (m2.getCompetitor1PersonId() != null) pids.add(m2.getCompetitor1PersonId());
            if (m2.getCompetitor2PersonId() != null) pids.add(m2.getCompetitor2PersonId());
        }
        Map<UUID, Person> personMap = pids.isEmpty()
            ? Map.of()
            : personRepository.findByIdInAndOrgId(new ArrayList<>(pids), orgId).stream()
                .collect(Collectors.toMap(Person::getId, Function.identity()));

        applyRound1Participants(orgId, m1, m1NewC1, m1NewC2, personMap);
        if (!m1.getId().equals(m2.getId())) {
            UUID m2NewC1 = side2 == 1 ? p1 : m2.getCompetitor1PersonId();
            UUID m2NewC2 = side2 == 2 ? p1 : m2.getCompetitor2PersonId();
            applyRound1Participants(orgId, m2, m2NewC1, m2NewC2, personMap);
        }

        bracket.setCustomized(true);
        bracket.setCustomizedAtUtc(Instant.now());
        bracket.setCustomizedBy(actorUserId);
        bracket.setUpdatedAtUtc(Instant.now());
        divisionRunRepository.save(bracket);

        JsonNode afterSnapshot = captureBracketSnapshot(divisionRunId);
        bracketAuditLogRepository.save(BracketAuditLog.builder()
            .orgId(orgId)
            .tournamentId(bracket.getTournamentId())
            .divisionRunId(divisionRunId)
            .actionType("MANUAL_SLOT_SWAP")
            .actorUserId(actorUserId)
            .wasCustomized(wasCustomized)
            .beforeSnapshotJson(beforeSnapshot)
            .afterSnapshotJson(afterSnapshot)
            .reason("Admin swapped Round-1 slots")
            .build());

        List<MatchOrHeat> updatedMatches = matchOrHeatRepository
            .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(divisionRunId);
        UUID swapDivId = bracket.getDivisionId() != null ? bracket.getDivisionId() : bracket.getId();
        trackerEventClient.emitBracketHop(
            orgId, swapDivId, bracket.getId(), "MODIFIED", "ADVANCE", bracket.getStatus(),
            actorUserId != null ? actorUserId.toString() : null, "USER", List.of("ADMIN"),
            "MANUAL_SLOT_SWAP", "Round-1 bracket slots swapped",
            "swap:" + bracket.getUpdatedAtUtc().toEpochMilli(),
            null, Map.of("bracketId", bracket.getId().toString(), "match1Id", match1Id.toString(), "match2Id", match2Id.toString())
        );
        return Map.of("bracket", bracket, "matches", updatedMatches);
    }

    @Transactional
    public Map<String, Object> reassignCompetitor(
        UUID orgId,
        UUID fromDivisionRunId,
        UUID personId,
        UUID toDivisionRunId,
        UUID actorUserId
    ) {
        DivisionRun fromRun = divisionRunRepository.findByIdAndOrgId(fromDivisionRunId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Source bracket not found"));
        DivisionRun toRun = divisionRunRepository.findByIdAndOrgId(toDivisionRunId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Target bracket not found"));

        if (!"QUEUED".equalsIgnoreCase(fromRun.getStatus()) || !"QUEUED".equalsIgnoreCase(toRun.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Both source and target brackets must be QUEUED to reassign");
        }

        Person person = personRepository.findByIdAndOrgId(personId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Competitor person not found"));

        JsonNode fromBefore = captureBracketSnapshot(fromDivisionRunId);
        List<UUID> fromPersonIds = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(fromDivisionRunId).stream()
            .map(CompetitorEntry::getPersonId)
            .filter(Objects::nonNull)
            .filter(id -> !id.equals(personId))
            .toList();

        matchOrHeatRepository.deleteByDivisionRunIdAndOrgId(fromDivisionRunId, orgId);
        competitorEntryRepository.deleteByDivisionRunIdAndOrgId(fromDivisionRunId, orgId);
        if (!fromPersonIds.isEmpty()) {
            Map<UUID, Person> map = personRepository.findByIdInAndOrgId(fromPersonIds, orgId).stream()
                .collect(Collectors.toMap(Person::getId, Function.identity()));
            List<Person> remaining = fromPersonIds.stream().map(map::get).filter(Objects::nonNull).toList();
            seedAndPopulateBracket(orgId, fromRun, remaining);
        }
        bracketAuditLogRepository.save(BracketAuditLog.builder()
            .orgId(orgId)
            .tournamentId(fromRun.getTournamentId())
            .divisionRunId(fromDivisionRunId)
            .actionType("COMPETITOR_REASSIGNED_OUT")
            .actorUserId(actorUserId)
            .wasCustomized(fromRun.isCustomized())
            .beforeSnapshotJson(fromBefore)
            .afterSnapshotJson(captureBracketSnapshot(fromDivisionRunId))
            .reason("Reassigned competitor " + person.getFirstName() + " " + person.getLastName())
            .build());

        JsonNode toBefore = captureBracketSnapshot(toDivisionRunId);
        List<UUID> toPersonIds = new ArrayList<>(competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(toDivisionRunId).stream()
            .map(CompetitorEntry::getPersonId)
            .filter(Objects::nonNull)
            .toList());
        if (!toPersonIds.contains(personId)) {
            toPersonIds.add(personId);
        }
        matchOrHeatRepository.deleteByDivisionRunIdAndOrgId(toDivisionRunId, orgId);
        competitorEntryRepository.deleteByDivisionRunIdAndOrgId(toDivisionRunId, orgId);
        Map<UUID, Person> toMap = personRepository.findByIdInAndOrgId(toPersonIds, orgId).stream()
            .collect(Collectors.toMap(Person::getId, Function.identity()));
        List<Person> targetPersons = toPersonIds.stream().map(toMap::get).filter(Objects::nonNull).toList();
        seedAndPopulateBracket(orgId, toRun, targetPersons);

        bracketAuditLogRepository.save(BracketAuditLog.builder()
            .orgId(orgId)
            .tournamentId(toRun.getTournamentId())
            .divisionRunId(toDivisionRunId)
            .actionType("COMPETITOR_REASSIGNED_IN")
            .actorUserId(actorUserId)
            .wasCustomized(toRun.isCustomized())
            .beforeSnapshotJson(toBefore)
            .afterSnapshotJson(captureBracketSnapshot(toDivisionRunId))
            .reason("Reassigned competitor " + person.getFirstName() + " " + person.getLastName())
            .build());

        UUID fromDivId = fromRun.getDivisionId() != null ? fromRun.getDivisionId() : fromRun.getId();
        UUID toDivId = toRun.getDivisionId() != null ? toRun.getDivisionId() : toRun.getId();
        String actorIdStr = actorUserId != null ? actorUserId.toString() : null;
        trackerEventClient.emitBracketHop(
            orgId, fromDivId, fromRun.getId(), "MODIFIED", "ADVANCE", fromRun.getStatus(),
            actorIdStr, "USER", List.of("ADMIN"),
            "COMPETITOR_REASSIGNED_OUT", "Competitor reassigned out of bracket",
            "reassign-out:" + personId + ":" + fromRun.getId(),
            null, Map.of("bracketId", fromRun.getId().toString(), "personId", personId.toString(), "targetBracketId", toRun.getId().toString())
        );
        trackerEventClient.emitBracketHop(
            orgId, toDivId, toRun.getId(), "MODIFIED", "ADVANCE", toRun.getStatus(),
            actorIdStr, "USER", List.of("ADMIN"),
            "COMPETITOR_REASSIGNED_IN", "Competitor reassigned into bracket",
            "reassign-in:" + personId + ":" + toRun.getId(),
            null, Map.of("bracketId", toRun.getId().toString(), "personId", personId.toString(), "sourceBracketId", fromRun.getId().toString())
        );

        return Map.of("fromBracket", fromRun, "toBracket", toRun);
    }

    /**
     * Requirement 8: When a new entrant registers or cancels on a pre-start (QUEUED) bracket,
     * automatically re-seed all entrants via BracketSeedingEngine EVEN IF isCustomized == true,
     * snapshotting prior manual seeds into bracket_audit_log and setting reseed_notice_json + SSE.
     */
    @Transactional
    public DivisionRun autoReseedForLiveRegistration(
        UUID orgId,
        UUID divisionRunId,
        UUID sourceSubmissionId,
        String reason
    ) {
        DivisionRun bracket = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bracket not found"));
        if (!"QUEUED".equalsIgnoreCase(bracket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Live bracket freeze: cannot auto-reseed bracket in status " + bracket.getStatus());
        }

        JsonNode beforeSnapshot = captureBracketSnapshot(divisionRunId);
        boolean wasCustomized = bracket.isCustomized();

        List<UUID> personIds = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(divisionRunId).stream()
            .map(CompetitorEntry::getPersonId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();

        matchOrHeatRepository.deleteByDivisionRunIdAndOrgId(divisionRunId, orgId);
        competitorEntryRepository.deleteByDivisionRunIdAndOrgId(divisionRunId, orgId);

        if (!personIds.isEmpty()) {
            Map<UUID, Person> personMap = personRepository.findByIdInAndOrgId(personIds, orgId).stream()
                .collect(Collectors.toMap(Person::getId, Function.identity()));
            List<Person> competitors = personIds.stream().map(personMap::get).filter(Objects::nonNull).toList();
            seedAndPopulateBracket(orgId, bracket, competitors);
        }

        Instant now = Instant.now();
        bracket.setCustomized(false);
        bracket.setCustomizedAtUtc(null);
        bracket.setCustomizedBy(null);
        bracket.setReseedNoticeJson(objectMapper.valueToTree(Map.of(
            "previousCustomized", wasCustomized,
            "reason", reason != null ? reason : "Live registration update",
            "sourceSubmissionId", sourceSubmissionId != null ? sourceSubmissionId.toString() : "",
            "competitorCount", personIds.size(),
            "reseededAtUtc", now.toString()
        )));
        bracket.setUpdatedAtUtc(now);
        DivisionRun saved = divisionRunRepository.save(bracket);

        JsonNode afterSnapshot = captureBracketSnapshot(divisionRunId);
        bracketAuditLogRepository.save(BracketAuditLog.builder()
            .orgId(orgId)
            .tournamentId(bracket.getTournamentId())
            .divisionRunId(divisionRunId)
            .actionType("AUTO_RESEED")
            .sourceSubmissionId(sourceSubmissionId)
            .wasCustomized(wasCustomized)
            .beforeSnapshotJson(beforeSnapshot)
            .afterSnapshotJson(afterSnapshot)
            .reason(reason)
            .build());

        sseService.broadcastBracketEvent(bracket.getTournamentId(), "BRACKET_RESEEDED", Map.of(
            "divisionRunId", divisionRunId.toString(),
            "previousCustomized", wasCustomized,
            "competitorCount", personIds.size(),
            "reason", reason != null ? reason : "Live registration update"
        ));

        return saved;
    }

    @Transactional
    public DivisionRun acknowledgeReseedNotice(UUID orgId, UUID divisionRunId) {
        DivisionRun bracket = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bracket not found"));
        bracket.setReseedNoticeJson(null);
        bracket.setUpdatedAtUtc(Instant.now());
        return divisionRunRepository.save(bracket);
    }

    @Transactional(readOnly = true)
    public List<BracketAuditLog> getAuditLog(UUID orgId, UUID divisionRunId) {
        divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bracket not found"));
        return bracketAuditLogRepository.findByDivisionRunIdOrderByCreatedAtUtcDesc(divisionRunId);
    }

    private void applyRound1Participants(
        UUID orgId,
        MatchOrHeat match,
        UUID c1Id,
        UUID c2Id,
        Map<UUID, Person> personMap
    ) {
        Person c1 = c1Id != null ? personMap.get(c1Id) : null;
        Person c2 = c2Id != null ? personMap.get(c2Id) : null;
        boolean isBye = (c1 == null || c2 == null);
        UUID winnerId = isBye ? (c1 != null ? c1.getId() : (c2 != null ? c2.getId() : null)) : null;

        match.setCompetitor1PersonId(c1Id);
        match.setCompetitor2PersonId(c2Id);
        match.setWinnerPersonId(winnerId);
        match.setStatus(isBye ? "BYE" : "PENDING");
        match.setParticipantsJson(buildParticipantsJson(c1, c2, winnerId, true));
        match.setUpdatedAtUtc(Instant.now());
        matchOrHeatRepository.save(match);

        if (match.getNextMatchId() != null) {
            matchOrHeatRepository.findByIdAndOrgId(match.getNextMatchId(), orgId).ifPresent(next -> {
                boolean isLeftParent = Objects.equals(next.getParentMatch1Id(), match.getId());
                UUID propagatedId = isBye ? winnerId : null;
                Person propagatedPerson = propagatedId != null ? personMap.get(propagatedId) : null;
                if (isLeftParent) {
                    next.setCompetitor1PersonId(propagatedId);
                } else {
                    next.setCompetitor2PersonId(propagatedId);
                }
                Person nextC1 = next.getCompetitor1PersonId() != null
                    ? personMap.getOrDefault(next.getCompetitor1PersonId(),
                        personRepository.findByIdAndOrgId(next.getCompetitor1PersonId(), orgId).orElse(null))
                    : null;
                Person nextC2 = next.getCompetitor2PersonId() != null
                    ? personMap.getOrDefault(next.getCompetitor2PersonId(),
                        personRepository.findByIdAndOrgId(next.getCompetitor2PersonId(), orgId).orElse(null))
                    : null;
                if (propagatedPerson != null && isLeftParent) nextC1 = propagatedPerson;
                if (propagatedPerson != null && !isLeftParent) nextC2 = propagatedPerson;
                next.setParticipantsJson(buildParticipantsJson(nextC1, nextC2, next.getWinnerPersonId(), false));
                next.setUpdatedAtUtc(Instant.now());
                matchOrHeatRepository.save(next);
            });
        }
    }

    private JsonNode captureBracketSnapshot(UUID divisionRunId) {
        ObjectNode snap = objectMapper.createObjectNode();
        ArrayNode entriesArr = objectMapper.createArrayNode();
        for (CompetitorEntry ce : competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(divisionRunId)) {
            ObjectNode item = objectMapper.createObjectNode();
            item.put("seed", ce.getSeed());
            if (ce.getPersonId() != null) item.put("personId", ce.getPersonId().toString());
            item.put("displayName", ce.getDisplayName());
            entriesArr.add(item);
        }
        snap.set("competitors", entriesArr);

        ArrayNode r1Arr = objectMapper.createArrayNode();
        for (MatchOrHeat m : matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(divisionRunId)) {
            if (m.getRoundNumber() == 1) {
                ObjectNode mNode = objectMapper.createObjectNode();
                mNode.put("matchId", m.getId().toString());
                mNode.put("position", m.getPositionInRound());
                if (m.getCompetitor1PersonId() != null) mNode.put("c1", m.getCompetitor1PersonId().toString());
                if (m.getCompetitor2PersonId() != null) mNode.put("c2", m.getCompetitor2PersonId().toString());
                mNode.put("status", m.getStatus());
                r1Arr.add(mNode);
            }
        }
        snap.set("round1", r1Arr);
        return snap;
    }

    private void deactivateBrackets(UUID orgId, List<DivisionRun> brackets) {
        if (brackets == null || brackets.isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        List<MatchOrHeat> matchesToCancel = new ArrayList<>();
        for (DivisionRun b : brackets) {
            b.setActive(false);
            b.setStatus("CANCELED");
            b.setUpdatedAtUtc(now);

            List<MatchOrHeat> matches = matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(b.getId());
            for (MatchOrHeat m : matches) {
                m.setStatus("CANCELED");
                m.setUpdatedAtUtc(now);
                matchesToCancel.add(m);
            }
        }
        divisionRunRepository.saveAll(brackets);
        if (!matchesToCancel.isEmpty()) {
            matchOrHeatRepository.saveAll(matchesToCancel);
        }
    }

    private void seedAndPopulateBracket(UUID orgId, DivisionRun bracket, List<Person> competitors) {
        seedAndPopulateBracket(orgId, bracket, competitors, loadSchoolMap(orgId));
    }

    private void seedAndPopulateBracket(
        UUID orgId,
        DivisionRun bracket,
        List<Person> competitors,
        Map<UUID, School> schoolMap
    ) {
        if (competitors.isEmpty()) {
            return;
        }
        Map<UUID, Person> personById = competitors.stream()
            .collect(Collectors.toMap(Person::getId, Function.identity(), (a, b) -> a));

        List<BracketSeedingEngine.SeedingCandidate> candidates = new ArrayList<>(competitors.size());
        for (Person p : competitors) {
            School school = p.getSchoolId() != null ? schoolMap.get(p.getSchoolId()) : null;
            String schoolName = school != null ? (school.getDisplayName() != null ? school.getDisplayName() : school.getName()) : null;
            String city = p.getCity() != null && !p.getCity().isBlank() ? p.getCity() : (school != null ? school.getCity() : null);
            String state = p.getState() != null && !p.getState().isBlank() ? p.getState() : (school != null ? school.getState() : null);
            candidates.add(new BracketSeedingEngine.SeedingCandidate(
                p.getId(),
                p.getFirstName() + " " + p.getLastName(),
                schoolName,
                city,
                state,
                0
            ));
        }

        long seed = bracket.getId() != null ? bracket.getId().getLeastSignificantBits() : 42L;
        BracketSeedingEngine.SeedingResult result = bracketSeedingEngine.seed(candidates, seed);

        List<Person> ordered = result.orderedSeeds().stream()
            .map(c -> personById.get(c.id()))
            .filter(Objects::nonNull)
            .toList();
        List<Person> round1Slots = result.round1Slots().stream()
            .map(c -> c != null ? personById.get(c.id()) : null)
            .toList();

        populateBracketEntriesAndMatches(orgId, bracket, ordered, round1Slots, schoolMap);
    }

    private List<Person> buildOrderedRound1Slots(List<Person> ordered) {
        if (ordered.size() <= 1) {
            return new ArrayList<>(ordered);
        }
        int n = ordered.size();
        int p = 1;
        while (p < n) {
            p <<= 1;
        }
        List<Person> slots = new ArrayList<>(p);
        partitionOrdered(ordered, p, slots);
        return slots;
    }

    private void partitionOrdered(List<Person> group, int capacity, List<Person> outSlots) {
        if (capacity == 2) {
            if (group.size() == 2) {
                outSlots.add(group.get(0));
                outSlots.add(group.get(1));
            } else if (group.size() == 1) {
                outSlots.add(group.get(0));
                outSlots.add(null);
            } else {
                outSlots.add(null);
                outSlots.add(null);
            }
            return;
        }
        int n = group.size();
        int leftCount = (n + 1) / 2;
        partitionOrdered(group.subList(0, leftCount), capacity / 2, outSlots);
        partitionOrdered(group.subList(leftCount, n), capacity / 2, outSlots);
    }

    private void populateBracketEntriesAndMatches(
        UUID orgId,
        DivisionRun bracket,
        List<Person> orderedCompetitors,
        List<Person> round1Slots
    ) {
        populateBracketEntriesAndMatches(orgId, bracket, orderedCompetitors, round1Slots, loadSchoolMap(orgId));
    }

    @Transactional(readOnly = true)
    public EventRules resolveEffectiveRules(UUID orgId, DivisionRun bracket) {
        EventConfig cfg = bracket.getEventConfigId() != null
            ? eventConfigRepository.findByIdAndOrgId(bracket.getEventConfigId(), orgId).orElse(null)
            : null;
        Division div = bracket.getDivisionId() != null
            ? divisionRepository.findByIdAndOrgId(bracket.getDivisionId(), orgId).orElse(null)
            : null;
        return effectiveRulesResolver.resolveForDivisionRun(cfg, div, bracket);
    }

    @Transactional(readOnly = true)
    public JsonNode resolveEffectiveRulesJson(UUID orgId, DivisionRun bracket) {
        EventConfig cfg = bracket.getEventConfigId() != null
            ? eventConfigRepository.findByIdAndOrgId(bracket.getEventConfigId(), orgId).orElse(null)
            : null;
        Division div = bracket.getDivisionId() != null
            ? divisionRepository.findByIdAndOrgId(bracket.getDivisionId(), orgId).orElse(null)
            : null;
        return effectiveRulesResolver.resolveJsonForDivisionRun(cfg, div, bracket);
    }

    private void populateBracketEntriesAndMatches(
        UUID orgId,
        DivisionRun bracket,
        List<Person> orderedCompetitors,
        List<Person> round1Slots,
        Map<UUID, School> schoolMap
    ) {
        List<CompetitorEntry> entriesToSave = new ArrayList<>(orderedCompetitors.size());
        Map<UUID, CompetitorRef> refById = new LinkedHashMap<>();
        for (int i = 0; i < orderedCompetitors.size(); i++) {
            Person p = orderedCompetitors.get(i);
            School school = p.getSchoolId() != null ? schoolMap.get(p.getSchoolId()) : null;
            String fullName = (p.getFirstName() + " " + p.getLastName()).trim();
            String publicName = PublicNameFormatter.toPublicDisplayName(p.getFirstName(), p.getLastName());
            String club = school != null ? (school.getDisplayName() != null ? school.getDisplayName() : school.getName()) : null;
            String city = p.getCity() != null && !p.getCity().isBlank() ? p.getCity() : (school != null ? school.getCity() : null);
            String state = p.getState() != null && !p.getState().isBlank() ? p.getState() : (school != null ? school.getState() : null);

            entriesToSave.add(CompetitorEntry.builder()
                .orgId(orgId)
                .divisionRunId(bracket.getId())
                .personId(p.getId())
                .sourceSubmissionId(p.getSourceSubmissionId())
                .competitorNumber(i + 1)
                .displayName(fullName)
                .publicDisplayName(publicName)
                .clubOrTeam(club)
                .city(city)
                .state(state)
                .seed(i + 1)
                .status("CHECKED_IN")
                .build());
            refById.put(p.getId(), new CompetitorRef(p.getId(), fullName, publicName, club, i + 1));
        }
        competitorEntryRepository.saveAll(entriesToSave);

        EventRules rules = resolveEffectiveRules(orgId, bracket);
        boolean isGroup = isGroupFormat(bracket, rules);

        if (!isGroup && orderedCompetitors.size() < 2) {
            return;
        }
        if (isGroup && orderedCompetitors.isEmpty()) {
            return;
        }

        List<MatchNode> generatedNodes;
        if (isGroup) {
            GroupOptions gOpts = toGroupOptions(bracket, rules);
            List<CompetitorRef> orderedRefs = orderedCompetitors.stream()
                .map(p -> refById.get(p.getId()))
                .filter(Objects::nonNull)
                .toList();
            generatedNodes = GroupProgressionEngine.generate(orderedRefs, gOpts);
        } else {
            BracketOptions bOpts = toBracketOptions(bracket, rules);
            List<CompetitorRef> slotRefs = round1Slots.stream()
                .map(p -> p != null ? refById.get(p.getId()) : null)
                .toList();
            generatedNodes = switch (bOpts.bracketType().toUpperCase(Locale.ROOT)) {
                case "DOUBLE_ELIMINATION" -> DoubleEliminationEngine.generate(slotRefs, bOpts);
                case "BRAZILIAN_REPECHAGE" -> BrazilianRepechageEngine.generate(slotRefs, bOpts);
                default -> SingleEliminationEngine.generate(slotRefs, bOpts);
            };
        }

        if (generatedNodes.isEmpty()) {
            return;
        }

        Map<UUID, Person> personById = orderedCompetitors.stream()
            .collect(Collectors.toMap(Person::getId, Function.identity(), (a, b) -> a));
        persistGeneratedNodes(orgId, bracket, generatedNodes, personById, refById, rules);
    }

    private void persistGeneratedNodes(
        UUID orgId,
        DivisionRun bracket,
        List<MatchNode> nodes,
        Map<UUID, Person> personById,
        Map<UUID, CompetitorRef> refById,
        EventRules rules
    ) {
        // Pass 1: Save all MatchOrHeat entities so JPA generates UUIDs cleanly
        List<MatchOrHeat> toCreate = new ArrayList<>(nodes.size());
        for (MatchNode n : nodes) {
            Person c1 = n.getCompetitor1PersonId() != null ? personById.get(n.getCompetitor1PersonId()) : null;
            Person c2 = n.getCompetitor2PersonId() != null ? personById.get(n.getCompetitor2PersonId()) : null;
            CompetitorRef ref1 = n.getCompetitor1PersonId() != null ? refById.get(n.getCompetitor1PersonId()) : null;
            CompetitorRef ref2 = n.getCompetitor2PersonId() != null ? refById.get(n.getCompetitor2PersonId()) : null;
            boolean isRound1 = n.getRoundNumber() == 1 && (n.getSection() == BracketSection.MAIN || n.getSection() == BracketSection.WINNERS);

            ObjectNode pJson = buildParticipantsJson(c1, c2, ref1, ref2, n, isRound1);
            toCreate.add(MatchOrHeat.builder()
                .orgId(orgId)
                .divisionRunId(bracket.getId())
                .roundNumber(n.getRoundNumber())
                .positionInRound(n.getPositionInRound())
                .competitor1PersonId(n.getCompetitor1PersonId())
                .competitor2PersonId(n.getCompetitor2PersonId())
                .winnerPersonId(n.getWinnerPersonId())
                .status(n.getStatus())
                .matchOrder(n.getMatchOrder())
                .matchIdentifier(n.getMatchIdentifier())
                .bracketSection(n.getSection() != null ? n.getSection().name() : BracketSection.MAIN.name())
                .participantsJson(pJson)
                .clockStateJson(defaultClockStateJson(rules))
                .build());
        }
        List<MatchOrHeat> saved = matchOrHeatRepository.saveAll(toCreate);

        // Pass 2: Link graph pointers using persisted UUIDs
        Map<UUID, UUID> nodeIdToPersistedId = new HashMap<>(nodes.size() * 2);
        for (int i = 0; i < nodes.size(); i++) {
            nodeIdToPersistedId.put(nodes.get(i).getId(), saved.get(i).getId());
        }
        List<MatchOrHeat> toLink = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            MatchNode n = nodes.get(i);
            MatchOrHeat entity = saved.get(i);
            boolean linked = false;
            if (n.getNextMatchId() != null) {
                entity.setNextMatchId(nodeIdToPersistedId.get(n.getNextMatchId()));
                linked = true;
            }
            if (n.getLoserNextMatchId() != null) {
                entity.setLoserNextMatchId(nodeIdToPersistedId.get(n.getLoserNextMatchId()));
                linked = true;
            }
            if (n.getParentMatch1Id() != null) {
                entity.setParentMatch1Id(nodeIdToPersistedId.get(n.getParentMatch1Id()));
                linked = true;
            }
            if (n.getParentMatch2Id() != null) {
                entity.setParentMatch2Id(nodeIdToPersistedId.get(n.getParentMatch2Id()));
                linked = true;
            }
            if (linked) {
                toLink.add(entity);
            }
        }
        if (!toLink.isEmpty()) {
            matchOrHeatRepository.saveAll(toLink);
        }

        UUID divId = bracket.getDivisionId() != null ? bracket.getDivisionId() : bracket.getId();
        boolean isBracket = TrackerEventClient.isBracketRun(bracket.getBracketType());
        for (MatchOrHeat m : saved) {
            trackerEventClient.emitMatchHop(
                orgId, divId, bracket.getId(), isBracket, m.getId(),
                "SCHEDULED", "START", m.getStatus(),
                null, "SYSTEM", List.of("SYSTEM"),
                "MATCH_SCHEDULED", "Match scheduled",
                "init:" + m.getId(),
                null, Map.of("matchId", m.getId().toString(), "roundNumber", m.getRoundNumber(), "positionInRound", m.getPositionInRound(), "status", m.getStatus())
            );
        }
    }

    /**
     * Advances a bracket match via the active progression engine (SINGLE_ELIMINATION,
     * DOUBLE_ELIMINATION, or BRAZILIAN_REPECHAGE). Enforces the No-Tie Bracket Invariant,
     * updates downstream matches (including GF2 reset/skip, dynamic repechage slotting,
     * and bronze playoffs), and persists resulting BracketResult placements (supporting dual bronze).
     */
    @Transactional
    public Map<String, Object> advanceMatch(
        UUID orgId,
        UUID divisionRunId,
        UUID matchId,
        UUID winnerPersonId,
        boolean isDq,
        boolean isMedicalForfeit
    ) {
        DivisionRun bracket = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bracket not found"));
        EventRules rules = resolveEffectiveRules(orgId, bracket);
        if (isGroupFormat(bracket, rules)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot bracket-advance a GROUP division");
        }
        if (winnerPersonId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "No-Tie Bracket Invariant: a valid winnerPersonId is required to finalize a bracket match");
        }

        List<MatchOrHeat> entities = matchOrHeatRepository
            .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(divisionRunId);
        List<CompetitorEntry> entries = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(divisionRunId);
        Map<UUID, CompetitorEntry> entryByPersonId = entries.stream()
            .filter(e -> e.getPersonId() != null)
            .collect(Collectors.toMap(CompetitorEntry::getPersonId, Function.identity(), (a, b) -> a));

        List<MatchNode> nodes = entities.stream().map(this::toMatchNode).toList();
        BracketOptions bOpts = toBracketOptions(bracket, rules);
        MatchFinalizationInput input = new MatchFinalizationInput(matchId, winnerPersonId, isDq, isMedicalForfeit);

        AdvancementOutcome outcome;
        try {
            outcome = switch (bOpts.bracketType().toUpperCase(Locale.ROOT)) {
                case "DOUBLE_ELIMINATION" -> DoubleEliminationEngine.advance(nodes, input, bOpts);
                case "BRAZILIAN_REPECHAGE" -> BrazilianRepechageEngine.advance(nodes, input, bOpts);
                default -> SingleEliminationEngine.advance(nodes, input, bOpts);
            };
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
        }

        Map<UUID, MatchNode> updatedNodeById = outcome.matches().stream()
            .collect(Collectors.toMap(MatchNode::getId, Function.identity()));
        Instant now = Instant.now();
        for (MatchOrHeat entity : entities) {
            MatchNode updated = updatedNodeById.get(entity.getId());
            if (updated == null) continue;
            entity.setCompetitor1PersonId(updated.getCompetitor1PersonId());
            entity.setCompetitor2PersonId(updated.getCompetitor2PersonId());
            entity.setWinnerPersonId(updated.getWinnerPersonId());
            entity.setStatus(updated.getStatus());
            entity.setParticipantsJson(syncParticipantsJsonFromNode(entity.getParticipantsJson(), updated, entryByPersonId));
            entity.setUpdatedAtUtc(now);
        }
        matchOrHeatRepository.saveAll(entities);

        List<BracketResult> savedResults = new ArrayList<>();
        if (!outcome.placements().isEmpty()) {
            for (PlacementResult pr : outcome.placements()) {
                if (pr.personId() == null) continue;
                BracketResult br = bracketResultRepository.findByDivisionRunIdAndPersonIdAndOrgId(divisionRunId, pr.personId(), orgId)
                    .map(existing -> {
                        existing.setPlacement(pr.placement());
                        existing.setRecordedAtUtc(now);
                        return bracketResultRepository.save(existing);
                    })
                    .orElseGet(() -> bracketResultRepository.save(BracketResult.builder()
                        .orgId(orgId)
                        .divisionRunId(divisionRunId)
                        .personId(pr.personId())
                        .placement(pr.placement())
                        .build()));
                savedResults.add(br);
            }
        }

        if (outcome.divisionComplete() && !"COMPLETED".equalsIgnoreCase(bracket.getStatus())) {
            bracket.setStatus("COMPLETED");
            bracket.setUpdatedAtUtc(now);
            divisionRunRepository.save(bracket);
        }

        sseService.broadcastBracketEvent(bracket.getTournamentId(), "BRACKET_PROGRESSED", Map.of(
            "divisionRunId", divisionRunId.toString(),
            "matchId", matchId.toString(),
            "winnerPersonId", winnerPersonId.toString(),
            "divisionComplete", outcome.divisionComplete()
        ));

        UUID divId = bracket.getDivisionId() != null ? bracket.getDivisionId() : bracket.getId();
        boolean isBracket = TrackerEventClient.isBracketRun(bracket.getBracketType());
        String winReason = isDq ? "DQ" : (isMedicalForfeit ? "MEDICAL_FORFEIT" : "MATCH_ADVANCED");
        trackerEventClient.emitMatchHop(
            orgId, divId, bracket.getId(), isBracket, matchId,
            "COMPLETED", "COMPLETE", "COMPLETED",
            null, "SYSTEM", List.of("SYSTEM"),
            winReason, "Match outcome finalized",
            "advance:" + matchId + ":" + winnerPersonId,
            null, Map.of("matchId", matchId.toString(), "winnerPersonId", winnerPersonId.toString(), "winReason", winReason, "status", "COMPLETED")
        );
        trackerEventClient.emitBracketHop(
            orgId, divId, bracket.getId(), "ROUND_ADVANCED", "ADVANCE", bracket.getStatus(),
            null, "SYSTEM", List.of("SYSTEM"),
            "ROUND_ADVANCED", "Bracket round progressed",
            "round:" + matchId + ":" + winnerPersonId,
            null, Map.of("bracketId", bracket.getId().toString(), "matchId", matchId.toString(), "divisionComplete", outcome.divisionComplete())
        );
        if (outcome.divisionComplete()) {
            trackerEventClient.emitBracketHop(
                orgId, divId, bracket.getId(), "COMPLETED", "COMPLETE", "COMPLETED",
                null, "SYSTEM", List.of("SYSTEM"),
                "BRACKET_COMPLETED", "Bracket completed",
                "complete:" + bracket.getId(),
                null, Map.of("bracketId", bracket.getId().toString(), "placementCount", savedResults.size(), "status", "COMPLETED")
            );
            trackerEventClient.emitDivisionHop(
                orgId, bracket.getTournamentId(), divId, "COMPLETED", "COMPLETE", "COMPLETED",
                null, "SYSTEM", List.of("SYSTEM"),
                "DIVISION_COMPLETED", "Division completed",
                "complete:" + bracket.getId(),
                null, Map.of("divisionId", divId.toString(), "divisionRunId", bracket.getId().toString(), "status", "COMPLETED")
            );
        }

        return Map.of(
            "bracket", bracket,
            "matches", entities,
            "placements", outcome.placements(),
            "results", savedResults,
            "divisionComplete", outcome.divisionComplete()
        );
    }

    /**
     * Computes live GROUP standings (INDIVIDUAL_HEAT or ROUND_ROBIN) and queue breakdown.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> computeGroupStandings(UUID orgId, UUID divisionRunId, boolean publicView) {
        DivisionRun bracket = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Division run not found"));
        return computeGroupStandingsInternal(orgId, bracket, publicView);
    }

    public Map<String, Object> computeGroupStandingsInternal(UUID orgId, DivisionRun bracket, boolean publicView) {
        EventRules rules = resolveEffectiveRules(orgId, bracket);
        GroupOptions gOpts = toGroupOptions(bracket, rules);
        List<CompetitorEntry> entries = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(bracket.getId());
        List<MatchOrHeat> matches = matchOrHeatRepository
            .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(bracket.getId());

        List<CompetitorRef> refs = entries.stream()
            .filter(e -> e.getPersonId() != null)
            .map(e -> new CompetitorRef(
                e.getPersonId(),
                publicView ? e.getPublicDisplayName() : e.getDisplayName(),
                e.getPublicDisplayName(),
                e.getClubOrTeam(),
                e.getSeed()
            ))
            .toList();

        List<GroupProgressionEngine.StandingRow> standings;
        boolean isAttemptRatio = "ATTEMPT_RATIO".equalsIgnoreCase(rules.scoringMode());
        if (gOpts.groupSubMode() == GroupSubMode.ROUND_ROBIN) {
            List<GroupProgressionEngine.RoundRobinMatchResult> rrResults = new ArrayList<>();
            for (MatchOrHeat m : matches) {
                boolean completed = "COMPLETED".equalsIgnoreCase(m.getStatus());
                double s1 = extractSideScore(m.getParticipantsJson(), "red");
                double s2 = extractSideScore(m.getParticipantsJson(), "blue");
                boolean draw = completed && m.getWinnerPersonId() == null && Double.compare(s1, s2) == 0;
                rrResults.add(new GroupProgressionEngine.RoundRobinMatchResult(
                    m.getCompetitor1PersonId(),
                    m.getCompetitor2PersonId(),
                    m.getWinnerPersonId(),
                    draw,
                    s1,
                    s2,
                    completed
                ));
            }
            standings = GroupProgressionEngine.calculateRoundRobinStandings(refs, rrResults, gOpts);
        } else {
            Map<String, Integer> divisionVotes = new HashMap<>();
            if (isAttemptRatio) {
                for (MatchOrHeat m : matches) {
                    JsonNode votesNode = m.getParticipantsJson() != null ? m.getParticipantsJson().path("tieBreakVotesByCompetitor") : null;
                    if (votesNode != null && votesNode.isObject()) {
                        for (var ve : votesNode.properties()) {
                            divisionVotes.put(ve.getKey(), ve.getValue().asInt(0));
                        }
                    }
                }
            }
            List<GroupProgressionEngine.AttemptRecord> attempts = new ArrayList<>();
            for (MatchOrHeat m : matches) {
                if (m.getCompetitor1PersonId() == null) continue;
                JsonNode pJson = m.getParticipantsJson();
                JsonNode red = pJson != null ? (pJson.has("active") && pJson.get("active").isObject() ? pJson.get("active") : pJson.path("red")) : null;
                int attemptNo = pJson != null && pJson.has("attemptNumber") ? pJson.get("attemptNumber").asInt(m.getRoundNumber()) : m.getRoundNumber();
                Double rawScore = extractNullableDouble(red, "rawScore", "score");
                Double adjScore = extractNullableDouble(red, "adjustedScore", "score");
                Long rawTimeMs = extractNullableLong(red, "rawTimeMs", "elapsedMs");
                Long adjTimeMs = extractNullableLong(red, "adjustedTimeMs", "rawTimeMs");
                if (adjTimeMs == null && "TIME_ONLY".equalsIgnoreCase(rules.scoringMode()) && m.getClockStateJson() != null && m.getClockStateJson().has("elapsedMs")) {
                    long elapsed = m.getClockStateJson().path("elapsedMs").asLong(0L);
                    long penMs = red != null ? red.path("timePenaltiesMs").asLong(0L) : 0L;
                    if (elapsed > 0 || "COMPLETED".equalsIgnoreCase(m.getStatus())) {
                        rawTimeMs = elapsed;
                        adjTimeMs = elapsed + penMs;
                    }
                }
                int penalties = red != null ? red.path("warnings").asInt(0) + red.path("penalties").asInt(0) : 0;
                String status = red != null && red.hasNonNull("finishStatus")
                    ? red.get("finishStatus").asString(m.getStatus())
                    : m.getStatus();
                Integer declaredCount = (red != null && red.hasNonNull("declaredCount")) ? red.get("declaredCount").asInt(0) : null;
                Integer completedCount = (red != null && red.hasNonNull("completedCount")) ? red.get("completedCount").asInt(0) : null;
                Double completionPct = (red != null && red.hasNonNull("completionPct")) ? red.get("completionPct").asDouble(0.0) : null;
                int sideVotes = (red != null && red.hasNonNull("tieBreakVotes")) ? red.get("tieBreakVotes").asInt(0) : 0;
                Integer votes = isAttemptRatio
                    ? divisionVotes.getOrDefault(m.getCompetitor1PersonId().toString(), sideVotes)
                    : null;
                attempts.add(new GroupProgressionEngine.AttemptRecord(
                    m.getCompetitor1PersonId(),
                    attemptNo,
                    rawScore,
                    adjScore,
                    rawTimeMs,
                    adjTimeMs,
                    penalties,
                    status,
                    declaredCount,
                    completedCount,
                    completionPct,
                    votes
                ));
            }
            standings = isAttemptRatio
                ? GroupProgressionEngine.calculateAttemptRatioStandings(refs, attempts, gOpts)
                : GroupProgressionEngine.calculateIndividualStandings(refs, attempts, gOpts);
        }

        List<Map<String, Object>> sanitizedRows = standings.stream()
            .map(row -> toStandingRowMap(row, publicView))
            .toList();

        Map<String, Object> queue = buildQueueSummary(entries, matches, publicView);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("groupSubMode", gOpts.groupSubMode().name());
        result.put("rankOrder", gOpts.rankOrder().name());
        result.put("attemptAggregation", gOpts.attemptAggregation().name());
        result.put("maxAttempts", gOpts.maxAttempts());
        result.put("advanceTopK", gOpts.advanceTopK());
        result.put("declarationsLocked", bracket.isDeclarationsLocked());
        result.put("declarationsLockedAtUtc", bracket.getDeclarationsLockedAtUtc());
        if (isAttemptRatio) {
            result.put("tieBreakers", List.of("COMPLETION_PERCENTAGE", "JUDGE_VOTE"));
        }
        result.put("standings", sanitizedRows);
        result.put("queue", queue);
        return result;
    }

    /**
     * Saves pre-break declaredCounts for active competitors in an ATTEMPT_RATIO division.
     * Rejects changes (409 CONFLICT) once declarationsLocked is true.
     * Optionally locks immediately when lock=true.
     */
    @Transactional
    public Map<String, Object> saveAttemptDeclarations(
        UUID orgId,
        UUID tournamentId,
        UUID divisionRunId,
        List<Map<String, Object>> declarations,
        boolean lock
    ) {
        DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .filter(d -> d.getTournamentId().equals(tournamentId))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Division run not found"));
        if (divRun.isDeclarationsLocked()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Declarations are already locked for this division; unlock first to modify.");
        }

        List<CompetitorEntry> entries = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(divisionRunId);
        List<MatchOrHeat> matches = matchOrHeatRepository
            .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(divisionRunId);
        Instant now = Instant.now();

        Map<UUID, Integer> byPersonId = new HashMap<>();
        Map<UUID, UUID> entryToPerson = new HashMap<>();
        for (CompetitorEntry e : entries) {
            if (e.getId() != null && e.getPersonId() != null) {
                entryToPerson.put(e.getId(), e.getPersonId());
            }
        }
        if (declarations != null) {
            for (Map<String, Object> row : declarations) {
                Object rawId = row.getOrDefault("competitorId", row.get("personId"));
                Object rawCount = row.get("declaredCount");
                if (rawId == null || rawCount == null) continue;
                UUID id = UUID.fromString(String.valueOf(rawId));
                UUID personId = entryToPerson.getOrDefault(id, id);
                int count = Math.max(0, Integer.parseInt(String.valueOf(rawCount)));
                byPersonId.put(personId, count);
            }
        }

        for (MatchOrHeat m : matches) {
            if (m.getCompetitor1PersonId() == null) continue;
            Integer decl = byPersonId.get(m.getCompetitor1PersonId());
            if (decl == null) continue;
            ObjectNode pJson = m.getParticipantsJson() != null && m.getParticipantsJson().isObject()
                ? (ObjectNode) m.getParticipantsJson().deepCopy()
                : objectMapper.createObjectNode();
            String key = (pJson.has("active") && pJson.get("active").isObject()) ? "active" : "red";
            ObjectNode side = (pJson.has(key) && pJson.get(key).isObject())
                ? (ObjectNode) pJson.get(key)
                : objectMapper.createObjectNode();
            side.put("declaredCount", decl);
            int curComp = side.path("completedCount").asInt(0);
            if (decl > 0 && curComp > decl) {
                curComp = decl;
                side.put("completedCount", curComp);
            }
            side.put("completionPct", MatchStateReducer.computeCompletionPct(curComp, decl));
            pJson.set(key, side);
            m.setParticipantsJson(pJson);
            m.setUpdatedAtUtc(now);
            matchOrHeatRepository.save(m);
        }

        if (lock) {
            return lockAttemptDeclarations(orgId, tournamentId, divisionRunId);
        }
        return buildDeclarationsResponse(divRun, entries, matches);
    }

    /**
     * Locks pre-break declarations once EVERY active (non-scratched / non-DNS) competitor has declaredCount > 0.
     */
    @Transactional
    public Map<String, Object> lockAttemptDeclarations(UUID orgId, UUID tournamentId, UUID divisionRunId) {
        DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .filter(d -> d.getTournamentId().equals(tournamentId))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Division run not found"));
        List<CompetitorEntry> entries = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(divisionRunId);
        List<MatchOrHeat> matches = matchOrHeatRepository
            .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(divisionRunId);

        Map<UUID, MatchOrHeat> matchByPerson = new HashMap<>();
        for (MatchOrHeat m : matches) {
            if (m.getCompetitor1PersonId() != null) {
                matchByPerson.putIfAbsent(m.getCompetitor1PersonId(), m);
            }
        }

        List<String> missing = new ArrayList<>();
        for (CompetitorEntry e : entries) {
            String st = e.getStatus() != null ? e.getStatus().toUpperCase(Locale.ROOT) : "ACTIVE";
            if ("SCRATCHED".equals(st) || "DNS".equals(st) || "WITHDRAWN".equals(st)) {
                continue;
            }
            MatchOrHeat m = matchByPerson.get(e.getPersonId());
            int decl = extractAttemptInt(m, "declaredCount");
            if (decl <= 0) {
                missing.add(e.getDisplayName() != null ? e.getDisplayName() : String.valueOf(e.getPersonId()));
            }
        }
        if (!missing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "All active competitors must declare > 0 attempted items before locking. Missing: " + String.join(", ", missing));
        }

        Instant now = Instant.now();
        divRun.setDeclarationsLocked(true);
        divRun.setDeclarationsLockedAtUtc(now);
        divRun.setUpdatedAtUtc(now);
        divRun = divisionRunRepository.save(divRun);

        sseService.broadcastBracketEvent(tournamentId, "DECLARATIONS_LOCKED", Map.of(
            "divisionRunId", divisionRunId.toString(),
            "declarationsLocked", true,
            "declarationsLockedAtUtc", now.toString()
        ));
        UUID lockDivId = divRun.getDivisionId() != null ? divRun.getDivisionId() : divRun.getId();
        trackerEventClient.emitDivisionHop(
            orgId, divRun.getTournamentId(), lockDivId, "DECLARATIONS_LOCKED", "ADVANCE", divRun.getStatus(),
            null, "USER", List.of("OPERATOR"),
            "DECLARATIONS_LOCKED", "Competitor declarations locked",
            "decl-lock:" + now.toEpochMilli(),
            Map.of("declarationsLocked", false),
            Map.of("divisionRunId", divisionRunId.toString(), "declarationsLocked", true)
        );
        return buildDeclarationsResponse(divRun, entries, matches);
    }

    /**
     * Unlocks pre-break declarations: allowed for operators ONLY if no competitor has broken boards yet.
     * Once breaking has started, requires ADMIN_ONLY + non-blank reasonCode (audited in BracketAuditLog).
     */
    @Transactional
    public Map<String, Object> unlockAttemptDeclarations(
        UUID orgId,
        UUID tournamentId,
        UUID divisionRunId,
        String reasonCode,
        boolean isAdmin
    ) {
        DivisionRun divRun = divisionRunRepository.findByIdAndOrgId(divisionRunId, orgId)
            .filter(d -> d.getTournamentId().equals(tournamentId))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Division run not found"));
        List<CompetitorEntry> entries = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(divisionRunId);
        List<MatchOrHeat> matches = matchOrHeatRepository
            .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(divisionRunId);

        boolean breakingStarted = matches.stream().anyMatch(m -> extractAttemptInt(m, "completedCount") > 0);
        if (breakingStarted) {
            if (!isAdmin) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Only Tournament Admins can unlock declarations after breaking has started.");
            }
            if (reasonCode == null || reasonCode.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "reasonCode is required to unlock declarations after breaking has started.");
            }
        }

        Instant now = Instant.now();
        divRun.setDeclarationsLocked(false);
        divRun.setDeclarationsLockedAtUtc(null);
        divRun.setUpdatedAtUtc(now);
        divRun = divisionRunRepository.save(divRun);

        bracketAuditLogRepository.save(BracketAuditLog.builder()
            .orgId(orgId)
            .tournamentId(tournamentId)
            .divisionRunId(divisionRunId)
            .actionType("DECLARATIONS_UNLOCKED")
            .reasonCode(reasonCode != null && !reasonCode.isBlank() ? reasonCode.trim() : "PRE_BREAK_UNLOCK")
            .reason(breakingStarted ? "Admin unlocked after breaking started" : "Unlocked prior to breaking")
            .createdAtUtc(now)
            .build());

        sseService.broadcastBracketEvent(tournamentId, "DECLARATIONS_UNLOCKED", Map.of(
            "divisionRunId", divisionRunId.toString(),
            "declarationsLocked", false
        ));
        UUID unlockDivId = divRun.getDivisionId() != null ? divRun.getDivisionId() : divRun.getId();
        String unlockReason = reasonCode != null && !reasonCode.isBlank() ? reasonCode.trim() : "PRE_BREAK_UNLOCK";
        trackerEventClient.emitDivisionHop(
            orgId, divRun.getTournamentId(), unlockDivId, "DECLARATIONS_UNLOCKED", "ADVANCE", divRun.getStatus(),
            null, "USER", List.of(isAdmin ? "ADMIN" : "OPERATOR"),
            unlockReason, "Competitor declarations unlocked",
            "decl-unlock:" + now.toEpochMilli(),
            Map.of("declarationsLocked", true),
            Map.of("divisionRunId", divisionRunId.toString(), "declarationsLocked", false, "reasonCode", unlockReason)
        );
        return buildDeclarationsResponse(divRun, entries, matches);
    }

    private Map<String, Object> buildDeclarationsResponse(DivisionRun divRun, List<CompetitorEntry> entries, List<MatchOrHeat> matches) {
        Map<UUID, MatchOrHeat> matchByPerson = new HashMap<>();
        for (MatchOrHeat m : matches) {
            if (m.getCompetitor1PersonId() != null) {
                matchByPerson.putIfAbsent(m.getCompetitor1PersonId(), m);
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (CompetitorEntry e : entries) {
            MatchOrHeat m = matchByPerson.get(e.getPersonId());
            int decl = extractAttemptInt(m, "declaredCount");
            int comp = extractAttemptInt(m, "completedCount");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("competitorId", e.getId());
            r.put("personId", e.getPersonId());
            r.put("displayName", e.getDisplayName());
            r.put("publicDisplayName", e.getPublicDisplayName());
            r.put("declaredCount", decl);
            r.put("completedCount", comp);
            r.put("completionPct", MatchStateReducer.computeCompletionPct(comp, decl));
            r.put("status", e.getStatus());
            rows.add(r);
        }
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("divisionRunId", divRun.getId());
        resp.put("declarationsLocked", divRun.isDeclarationsLocked());
        resp.put("declarationsLockedAtUtc", divRun.getDeclarationsLockedAtUtc());
        resp.put("declarations", rows);
        return resp;
    }

    private int extractAttemptInt(MatchOrHeat m, String field) {
        if (m == null || m.getParticipantsJson() == null) return 0;
        JsonNode p = m.getParticipantsJson();
        JsonNode side = (p.has("active") && p.get("active").isObject()) ? p.get("active") : p.path("red");
        return side != null && side.hasNonNull(field) ? side.get(field).asInt(0) : 0;
    }

    /**
     * Advances Top-K competitors from a completed/live GROUP division into a linked Finals Bracket.
     */
    @Transactional
    public DivisionRun advanceGroupTopKToBracket(UUID orgId, UUID groupDivisionRunId, Integer overrideTopK, String targetBracketType) {
        DivisionRun groupRun = divisionRunRepository.findByIdAndOrgId(groupDivisionRunId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Group division not found"));
        EventRules rules = resolveEffectiveRules(orgId, groupRun);
        GroupOptions gOpts = toGroupOptions(groupRun, rules);
        int k = overrideTopK != null && overrideTopK > 0 ? overrideTopK : gOpts.advanceTopK();
        if (k < 2) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "advanceTopK must be at least 2 to seed a Finals Bracket");
        }

        List<CompetitorEntry> entries = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(groupDivisionRunId);
        List<MatchOrHeat> matches = matchOrHeatRepository
            .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(groupDivisionRunId);
        List<CompetitorRef> refs = entries.stream()
            .filter(e -> e.getPersonId() != null)
            .map(e -> new CompetitorRef(e.getPersonId(), e.getDisplayName(), e.getPublicDisplayName(), e.getClubOrTeam(), e.getSeed()))
            .toList();

        List<GroupProgressionEngine.StandingRow> standings;
        if (gOpts.groupSubMode() == GroupSubMode.ROUND_ROBIN) {
            List<GroupProgressionEngine.RoundRobinMatchResult> rr = matches.stream().map(m -> new GroupProgressionEngine.RoundRobinMatchResult(
                m.getCompetitor1PersonId(), m.getCompetitor2PersonId(), m.getWinnerPersonId(),
                "COMPLETED".equalsIgnoreCase(m.getStatus()) && m.getWinnerPersonId() == null,
                extractSideScore(m.getParticipantsJson(), "red"),
                extractSideScore(m.getParticipantsJson(), "blue"),
                "COMPLETED".equalsIgnoreCase(m.getStatus())
            )).toList();
            standings = GroupProgressionEngine.calculateRoundRobinStandings(refs, rr, gOpts);
        } else {
            List<GroupProgressionEngine.AttemptRecord> attempts = matches.stream()
                .filter(m -> m.getCompetitor1PersonId() != null)
                .map(m -> {
                    JsonNode red = m.getParticipantsJson() != null ? m.getParticipantsJson().path("red") : null;
                    return new GroupProgressionEngine.AttemptRecord(
                        m.getCompetitor1PersonId(), m.getRoundNumber(),
                        extractNullableDouble(red, "rawScore", "score"),
                        extractNullableDouble(red, "adjustedScore", "score"),
                        extractNullableLong(red, "rawTimeMs", "elapsedMs"),
                        extractNullableLong(red, "adjustedTimeMs", "rawTimeMs"),
                        red != null ? red.path("warnings").asInt(0) : 0,
                        m.getStatus()
                    );
                })
                .toList();
            standings = GroupProgressionEngine.calculateIndividualStandings(refs, attempts, gOpts);
        }

        List<CompetitorRef> topK = GroupProgressionEngine.selectTopKForBracket(standings, k);
        if (topK.size() < 2) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Not enough eligible competitors to advance to Finals Bracket");
        }

        List<UUID> qualifierIds = topK.stream().map(CompetitorRef::personId).toList();
        Map<UUID, Person> personMap = personRepository.findByIdInAndOrgId(qualifierIds, orgId).stream()
            .collect(Collectors.toMap(Person::getId, Function.identity()));
        List<Person> orderedQualifiers = qualifierIds.stream().map(personMap::get).filter(Objects::nonNull).toList();

        String bType = targetBracketType != null && !targetBracketType.isBlank()
            ? targetBracketType
            : (rules.bracketConfig() != null && rules.bracketConfig().bracketType() != null
                ? rules.bracketConfig().bracketType()
                : "SINGLE_ELIMINATION");

        String finalsName = (groupRun.getDisplayName() != null ? groupRun.getDisplayName() : groupRun.getName()) + " — Finals";
        DivisionRun finalsRun = divisionRunRepository.save(DivisionRun.builder()
            .orgId(orgId)
            .tournamentId(groupRun.getTournamentId())
            .eventConfigId(groupRun.getEventConfigId())
            .divisionId(groupRun.getDivisionId())
            .name(finalsName)
            .displayName(finalsName)
            .bracketType(bType)
            .status("QUEUED")
            .isExhibition(groupRun.isExhibition())
            .isActive(true)
            .build());

        populateBracketEntriesAndMatches(orgId, finalsRun, orderedQualifiers, buildOrderedRound1Slots(orderedQualifiers));
        UUID groupDivId = groupRun.getDivisionId() != null ? groupRun.getDivisionId() : groupRun.getId();
        trackerEventClient.emitBracketHop(
            orgId, groupDivId, groupRun.getId(), "ROUND_ADVANCED", "ADVANCE", groupRun.getStatus(),
            null, "SYSTEM", List.of("SYSTEM"),
            "TOP_K_ADVANCED", "Top-K qualifiers advanced to finals bracket",
            "top-k:" + finalsRun.getId(),
            null, Map.of("sourceBracketId", groupRun.getId().toString(), "finalsBracketId", finalsRun.getId().toString(), "qualifierCount", orderedQualifiers.size())
        );
        trackerEventClient.emitBracketHop(
            orgId, groupDivId, finalsRun.getId(), "GENERATED", "START", finalsRun.getStatus(),
            null, "SYSTEM", List.of("SYSTEM"),
            "FINALS_BRACKET_GENERATED", "Finals bracket generated from top-K qualifiers",
            "init:" + finalsRun.getId(),
            null, Map.of("bracketId", finalsRun.getId().toString(), "bracketType", finalsRun.getBracketType(), "competitorCount", orderedQualifiers.size())
        );
        return finalsRun;
    }

    /**
     * Builds the rich bracket/group/scoreboard payload shared across authenticated BracketController
     * and public PublicTournamentController (strictly masking PII to First L. when publicView == true).
     */
    @Transactional(readOnly = true)
    public Map<String, Object> buildRichDivisionPayload(UUID orgId, DivisionRun bracket, boolean publicView) {
        Tournament tournament = tournamentRepository.findById(bracket.getTournamentId()).orElse(null);
        EventConfig eventConfig = bracket.getEventConfigId() != null
            ? eventConfigRepository.findByIdAndOrgId(bracket.getEventConfigId(), orgId).orElse(null)
            : null;
        Division division = bracket.getDivisionId() != null
            ? divisionRepository.findByIdAndOrgId(bracket.getDivisionId(), orgId).orElse(null)
            : null;

        JsonNode effectiveRulesJson = effectiveRulesResolver.resolveJsonForDivisionRun(eventConfig, division, bracket);
        EventRules rules = effectiveRulesResolver.toEventRules(effectiveRulesJson);
        boolean isGroup = isGroupFormat(bracket, rules);

        List<CompetitorEntry> entries = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(bracket.getId());
        List<MatchOrHeat> matches = matchOrHeatRepository
            .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(bracket.getId());
        List<BracketResult> results = bracketResultRepository
            .findByDivisionRunIdAndOrgIdOrderByPlacementAsc(bracket.getId(), orgId);

        List<Map<String, Object>> matchTree = new ArrayList<>(matches.size());
        List<Map<String, Object>> mainMatches = new ArrayList<>();
        List<Map<String, Object>> lowerMatches = new ArrayList<>();
        List<Map<String, Object>> grandFinalsMatches = new ArrayList<>();
        List<Map<String, Object>> groupMatches = new ArrayList<>();

        for (MatchOrHeat m : matches) {
            Map<String, Object> node = toRichMatchMap(m, publicView);
            matchTree.add(node);
            String section = String.valueOf(node.get("bracketSection"));
            switch (section) {
                case "LOSERS", "REPECHAGE", "BRONZE" -> lowerMatches.add(node);
                case "GRAND_FINALS" -> grandFinalsMatches.add(node);
                case "GROUP_HEAT", "ROUND_ROBIN" -> groupMatches.add(node);
                default -> mainMatches.add(node);
            }
        }

        Map<String, Object> sections = new LinkedHashMap<>();
        sections.put("mainMatches", mainMatches);
        sections.put("lowerMatches", lowerMatches);
        sections.put("grandFinalsMatches", grandFinalsMatches);
        sections.put("groupMatches", groupMatches);

        Map<String, Object> groupData = isGroup
            ? computeGroupStandingsInternal(orgId, bracket, publicView)
            : Map.of("standings", List.of(), "queue", buildQueueSummary(entries, matches, publicView));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("competitionFormat", isGroup ? "GROUP" : "BRACKET");
        payload.put("effectiveRules", effectiveRulesJson);
        payload.put("lockedRules", bracket.getLockedRulesJson() != null ? bracket.getLockedRulesJson() : effectiveRulesJson);
        payload.put("matchTree", matchTree);
        payload.put("sections", sections);
        payload.put("groupStandings", groupData.get("standings"));
        payload.put("queue", groupData.get("queue"));
        if (tournament != null) {
            Map<String, Object> tMeta = new LinkedHashMap<>();
            tMeta.put("id", tournament.getId());
            tMeta.put("name", tournament.getName());
            tMeta.put("status", tournament.getStatus());
            tMeta.put("broadcastBanner", tournament.getSettingsJson() != null && tournament.getSettingsJson().has("broadcastBanner")
                ? tournament.getSettingsJson().get("broadcastBanner").asString(null) : null);
            tMeta.put("terminology", tournament.getSettingsJson() != null ? tournament.getSettingsJson().get("terminology") : null);
            payload.put("tournament", tMeta);
        }
        if (division != null) {
            Map<String, Object> dMeta = new LinkedHashMap<>();
            dMeta.put("id", division.getId());
            dMeta.put("name", division.getName());
            dMeta.put("displayName", division.getDisplayName() != null ? division.getDisplayName() : division.getName());
            payload.put("division", dMeta);
        }
        if (eventConfig != null) {
            Map<String, Object> ecMeta = new LinkedHashMap<>();
            ecMeta.put("id", eventConfig.getId());
            ecMeta.put("code", eventConfig.getCode());
            ecMeta.put("name", eventConfig.getName());
            ecMeta.put("scoringEngineType", eventConfig.getScoringEngineType());
            ecMeta.put("scoreboardTemplate", eventConfig.getScoreboardTemplate());
            payload.put("eventConfig", ecMeta);
        }

        if (publicView) {
            Map<UUID, String> publicNamesByPerson = entries.stream()
                .filter(e -> e.getPersonId() != null)
                .collect(Collectors.toMap(CompetitorEntry::getPersonId, CompetitorEntry::getPublicDisplayName, (a, b) -> a));
            payload.put("results", results.stream().map(r -> Map.<String, Object>of(
                "placement", r.getPlacement(),
                "publicDisplayName", publicNamesByPerson.getOrDefault(r.getPersonId(), "Competitor")
            )).toList());
        } else {
            payload.put("bracket", bracket);
            payload.put("competitors", entries);
            payload.put("matches", matches);
            payload.put("results", results);
        }

        return payload;
    }

    private Map<String, Object> toRichMatchMap(MatchOrHeat m, boolean publicView) {
        MatchParticipantsHelper.normalizeMatch(m, objectMapper);
        JsonNode pJson = publicView
            ? MatchParticipantsHelper.sanitizeForPublic(m.getParticipantsJson(), objectMapper)
            : m.getParticipantsJson();
        String section = m.getBracketSection() != null && !m.getBracketSection().isBlank()
            ? m.getBracketSection()
            : (pJson != null && pJson.hasNonNull("bracketSection") ? pJson.get("bracketSection").asString("MAIN") : "MAIN");
        String roundLabel = pJson != null && pJson.hasNonNull("roundLabel")
            ? pJson.get("roundLabel").asString("Round " + m.getRoundNumber())
            : "Round " + m.getRoundNumber();

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", m.getId());
        map.put("matchIdentifier", m.getMatchIdentifier());
        map.put("bracketSection", section);
        map.put("roundLabel", roundLabel);
        map.put("roundNumber", m.getRoundNumber());
        map.put("positionInRound", m.getPositionInRound());
        map.put("matchOrder", m.getMatchOrder());
        map.put("nextMatchId", m.getNextMatchId());
        map.put("loserNextMatchId", m.getLoserNextMatchId());
        map.put("parentMatch1Id", m.getParentMatch1Id());
        map.put("parentMatch2Id", m.getParentMatch2Id());
        map.put("status", m.getStatus());
        map.put("winnerPersonId", m.getWinnerPersonId());
        map.put("participantsJson", pJson);
        map.put("clockStateJson", m.getClockStateJson());
        return map;
    }

    private Map<String, Object> buildQueueSummary(List<CompetitorEntry> entries, List<MatchOrHeat> matches, boolean publicView) {
        List<Map<String, Object>> upNow = new ArrayList<>();
        List<Map<String, Object>> onDeck = new ArrayList<>();
        List<Map<String, Object>> inTheHole = new ArrayList<>();
        List<Map<String, Object>> holding = new ArrayList<>();
        List<Map<String, Object>> completed = new ArrayList<>();

        Set<UUID> livePersonIds = new HashSet<>();
        Set<UUID> stagedPersonIds = new HashSet<>();
        Set<UUID> completedPersonIds = new HashSet<>();
        for (MatchOrHeat m : matches) {
            if ("LIVE".equalsIgnoreCase(m.getStatus())) {
                if (m.getCompetitor1PersonId() != null) livePersonIds.add(m.getCompetitor1PersonId());
                if (m.getCompetitor2PersonId() != null) livePersonIds.add(m.getCompetitor2PersonId());
            } else if ("STAGED".equalsIgnoreCase(m.getStatus())) {
                if (m.getCompetitor1PersonId() != null) stagedPersonIds.add(m.getCompetitor1PersonId());
                if (m.getCompetitor2PersonId() != null) stagedPersonIds.add(m.getCompetitor2PersonId());
            } else if ("COMPLETED".equalsIgnoreCase(m.getStatus())) {
                if (m.getCompetitor1PersonId() != null) completedPersonIds.add(m.getCompetitor1PersonId());
                if (m.getCompetitor2PersonId() != null) completedPersonIds.add(m.getCompetitor2PersonId());
            }
        }

        for (CompetitorEntry ce : entries) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", ce.getId());
            if (!publicView && ce.getPersonId() != null) {
                item.put("personId", ce.getPersonId());
                item.put("displayName", ce.getDisplayName());
            }
            item.put("publicDisplayName", ce.getPublicDisplayName());
            item.put("clubOrTeam", ce.getClubOrTeam() != null ? ce.getClubOrTeam() : "");
            item.put("seed", ce.getSeed());
            item.put("competitorNumber", ce.getCompetitorNumber());

            String st = ce.getStatus() != null ? ce.getStatus().toUpperCase(Locale.ROOT) : "CHECKED_IN";
            if ("HOLDING".equals(st)) {
                item.put("queueStatus", "HOLDING");
                holding.add(item);
            } else if ("UP_NOW".equals(st) || (ce.getPersonId() != null && livePersonIds.contains(ce.getPersonId()))) {
                item.put("queueStatus", "UP_NOW");
                upNow.add(item);
            } else if ("ON_DECK".equals(st) || (ce.getPersonId() != null && stagedPersonIds.contains(ce.getPersonId()))) {
                item.put("queueStatus", "ON_DECK");
                onDeck.add(item);
            } else if ("COMPLETED".equals(st) || (ce.getPersonId() != null && completedPersonIds.contains(ce.getPersonId()) && !stagedPersonIds.contains(ce.getPersonId()))) {
                item.put("queueStatus", "COMPLETED");
                completed.add(item);
            } else {
                item.put("queueStatus", "IN_THE_HOLE");
                inTheHole.add(item);
            }
        }

        Map<String, Object> queue = new LinkedHashMap<>();
        queue.put("upNow", upNow);
        queue.put("onDeck", onDeck);
        queue.put("inTheHole", inTheHole);
        queue.put("holding", holding);
        queue.put("completed", completed);
        return queue;
    }

    private Map<String, Object> toStandingRowMap(GroupProgressionEngine.StandingRow row, boolean publicView) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rank", row.rank());
        m.put("tied", row.tied());
        if (!publicView) {
            m.put("personId", row.personId());
            m.put("displayName", row.fullName());
        }
        m.put("publicDisplayName", row.publicDisplayName());
        m.put("clubOrTeam", row.clubOrTeam() != null ? row.clubOrTeam() : "");
        m.put("seed", row.seed());
        m.put("queueStatus", row.queueStatus());
        m.put("attemptsCompleted", row.attemptsCompleted());
        m.put("maxAttempts", row.maxAttempts());
        m.put("bestOrTotalScore", row.bestOrTotalScore());
        m.put("bestOrTotalTimeMs", row.bestOrTotalTimeMs());
        m.put("totalPenalties", row.totalPenalties());
        m.put("deltaToFirstScore", row.deltaToFirstScore());
        m.put("deltaToFirstTimeMs", row.deltaToFirstTimeMs());
        m.put("wins", row.wins());
        m.put("draws", row.draws());
        m.put("losses", row.losses());
        m.put("matchPoints", row.matchPoints());
        m.put("pointsFor", row.pointsFor());
        m.put("pointsAgainst", row.pointsAgainst());
        m.put("differential", row.differential());
        m.put("finishStatus", row.finishStatus());
        m.put("declaredCount", row.declaredCount());
        m.put("completedCount", row.completedCount());
        m.put("completionPct", row.completionPct());
        m.put("tieBreakVotes", row.tieBreakVotes());
        m.put("needsJudgeVote", row.needsJudgeVote());
        return m;
    }

    private boolean isGroupFormat(DivisionRun bracket, EventRules rules) {
        String bt = bracket.getBracketType() != null ? bracket.getBracketType().toUpperCase(Locale.ROOT) : "";
        if ("GROUP".equals(bt) || "ROUND_ROBIN".equals(bt) || "SCORED".equals(bt) || "INDIVIDUAL_HEAT".equals(bt)) {
            return true;
        }
        return rules != null && "GROUP".equalsIgnoreCase(rules.competitionFormat());
    }

    private BracketOptions toBracketOptions(DivisionRun bracket, EventRules rules) {
        EventRules.BracketConfig bc = rules != null && rules.bracketConfig() != null
            ? rules.bracketConfig()
            : EventRules.BracketConfig.defaults();
        String bt = bracket.getBracketType();
        if (bt == null || bt.isBlank() || "SINGLE_ELIMINATION".equalsIgnoreCase(bt)) {
            if (bc.bracketType() != null && !bc.bracketType().isBlank()) {
                bt = bc.bracketType();
            } else {
                bt = "SINGLE_ELIMINATION";
            }
        }
        return new BracketOptions(
            bt,
            BronzePolicy.fromString(bc.bronzePolicy()),
            bc.grandFinalsReset(),
            RepechageVariant.fromString(bc.repechageVariant()),
            Math.max(3, bc.repechageMinCompetitors()),
            bc.skipTrueSecondIfAlreadyMet(),
            bc.dqDropsToLosers()
        );
    }

    private GroupOptions toGroupOptions(DivisionRun bracket, EventRules rules) {
        EventRules.GroupConfig gc = rules != null && rules.groupConfig() != null
            ? rules.groupConfig()
            : EventRules.GroupConfig.defaults();
        GroupSubMode subMode = "ROUND_ROBIN".equalsIgnoreCase(bracket.getBracketType())
            ? GroupSubMode.ROUND_ROBIN
            : GroupSubMode.fromString(gc.groupSubMode());
        RankOrder defaultOrder = (rules != null && "TIME_ONLY".equalsIgnoreCase(rules.scoringMode()))
            ? RankOrder.ASC
            : RankOrder.DESC;
        return new GroupOptions(
            subMode,
            RankOrder.fromString(gc.rankOrder(), defaultOrder),
            Math.max(1, gc.maxAttempts()),
            AttemptAggregation.fromString(gc.attemptAggregation()),
            gc.tieBreakers() != null ? gc.tieBreakers() : List.of("NEXT_BEST_ATTEMPT", "FEWEST_PENALTIES"),
            Math.max(0, gc.advanceTopK()),
            3.0,
            1.0,
            0.0
        );
    }

    private MatchNode toMatchNode(MatchOrHeat e) {
        JsonNode p = e.getParticipantsJson();
        BracketSection section = BracketSection.MAIN;
        String rawSec = e.getBracketSection() != null ? e.getBracketSection()
            : (p != null ? p.path("bracketSection").asString("MAIN") : "MAIN");
        try {
            section = BracketSection.valueOf(rawSec.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {}

        String roundLabel = p != null ? p.path("roundLabel").asString("Round " + e.getRoundNumber()) : "Round " + e.getRoundNumber();
        MatchNode n = new MatchNode(e.getId(), section, roundLabel, e.getRoundNumber(), e.getPositionInRound(), e.getMatchOrder(), e.getMatchIdentifier());
        n.setNextMatchId(e.getNextMatchId());
        n.setLoserNextMatchId(e.getLoserNextMatchId());
        n.setParentMatch1Id(e.getParentMatch1Id());
        n.setParentMatch2Id(e.getParentMatch2Id());
        n.setCompetitor1PersonId(e.getCompetitor1PersonId());
        n.setCompetitor2PersonId(e.getCompetitor2PersonId());
        n.setWinnerPersonId(e.getWinnerPersonId());
        n.setStatus(e.getStatus());

        if (p != null && p.isObject()) {
            n.setNextMatchSlot(p.path("nextMatchSlot").asInt(e.getPositionInRound() % 2 == 1 ? 1 : 2));
            n.setLoserNextMatchSlot(p.path("loserNextMatchSlot").asInt(e.getPositionInRound() % 2 == 1 ? 1 : 2));
            n.setSlot1Bye(p.path("slot1Bye").asBoolean(false));
            n.setSlot2Bye(p.path("slot2Bye").asBoolean(false));
            n.setWinnerByDq(p.path("winnerByDq").asBoolean(false));
            n.setLoserDq(p.path("loserDq").asBoolean(false));
            n.setPlaceholder1Label(p.path("placeholder1Label").asString(null));
            n.setPlaceholder2Label(p.path("placeholder2Label").asString(null));
            if (p.hasNonNull("loserId")) {
                try { n.setLoserPersonId(UUID.fromString(p.get("loserId").asString())); } catch (Exception ignored) {}
            } else if (e.getWinnerPersonId() != null) {
                if (Objects.equals(e.getWinnerPersonId(), e.getCompetitor1PersonId())) {
                    n.setLoserPersonId(e.getCompetitor2PersonId());
                } else if (Objects.equals(e.getWinnerPersonId(), e.getCompetitor2PersonId())) {
                    n.setLoserPersonId(e.getCompetitor1PersonId());
                }
            }
        }
        return n;
    }

    private ObjectNode syncParticipantsJsonFromNode(JsonNode existing, MatchNode node, Map<UUID, CompetitorEntry> entryByPersonId) {
        ObjectNode root = existing != null && existing.isObject()
            ? (ObjectNode) existing.deepCopy()
            : objectMapper.createObjectNode();

        root.put("bracketSection", node.getSection().name());
        if (node.getRoundLabel() != null) root.put("roundLabel", node.getRoundLabel());
        root.put("nextMatchSlot", node.getNextMatchSlot());
        root.put("loserNextMatchSlot", node.getLoserNextMatchSlot());
        root.put("slot1Bye", node.isSlot1Bye());
        root.put("slot2Bye", node.isSlot2Bye());
        root.put("winnerByDq", node.isWinnerByDq());
        root.put("loserDq", node.isLoserDq());

        applySlotToParticipants(root, "red", "competitor1Id", "competitor1Name", node.getCompetitor1PersonId(), node.isSlot1Bye(), node.getPlaceholder1Label(), entryByPersonId);
        applySlotToParticipants(root, "blue", "competitor2Id", "competitor2Name", node.getCompetitor2PersonId(), node.isSlot2Bye(), node.getPlaceholder2Label(), entryByPersonId);

        if (node.getWinnerPersonId() != null) {
            root.put("winnerId", node.getWinnerPersonId().toString());
        }
        if (node.getLoserPersonId() != null) {
            root.put("loserId", node.getLoserPersonId().toString());
        }
        return root;
    }

    private void applySlotToParticipants(
        ObjectNode root,
        String side,
        String idField,
        String nameField,
        UUID personId,
        boolean isBye,
        String placeholder,
        Map<UUID, CompetitorEntry> entryByPersonId
    ) {
        if (personId != null) {
            CompetitorEntry ce = entryByPersonId.get(personId);
            String fullName = ce != null ? ce.getDisplayName() : "Competitor";
            String pubName = ce != null ? ce.getPublicDisplayName() : "Competitor";
            String club = ce != null && ce.getClubOrTeam() != null ? ce.getClubOrTeam() : "";
            root.put(idField, personId.toString());
            root.put(nameField, fullName);
            ObjectNode corner = root.has(side) && root.get(side).isObject()
                ? (ObjectNode) root.get(side)
                : buildCornerNode(personId.toString(), pubName, club);
            corner.put("personId", personId.toString());
            corner.put("publicDisplayName", pubName);
            corner.put("club", club);
            root.set(side, corner);
        } else if (!root.has(side) || !root.get(side).isObject()) {
            String label = isBye ? "BYE" : (placeholder != null ? placeholder : "TBD");
            root.set(side, buildCornerNode(null, label, ""));
        }
    }

    private ObjectNode buildParticipantsJson(Person c1, Person c2, UUID winnerId, boolean isRound1) {
        return buildParticipantsJson(c1, c2, null, null, null, isRound1, winnerId);
    }

    private ObjectNode buildParticipantsJson(
        Person c1,
        Person c2,
        CompetitorRef ref1,
        CompetitorRef ref2,
        MatchNode node,
        boolean isRound1
    ) {
        return buildParticipantsJson(c1, c2, ref1, ref2, node, isRound1, node != null ? node.getWinnerPersonId() : null);
    }

    private ObjectNode buildParticipantsJson(
        Person c1,
        Person c2,
        CompetitorRef ref1,
        CompetitorRef ref2,
        MatchNode node,
        boolean isRound1,
        UUID winnerId
    ) {
        ObjectNode obj = objectMapper.createObjectNode();
        String fallback1 = isRound1 || (node != null && node.isSlot1Bye())
            ? "BYE"
            : (node != null && node.getPlaceholder1Label() != null ? node.getPlaceholder1Label() : "TBD");
        String fallback2 = isRound1 || (node != null && node.isSlot2Bye())
            ? "BYE"
            : (node != null && node.getPlaceholder2Label() != null ? node.getPlaceholder2Label() : "TBD");

        if (c1 != null) {
            String fullName = (c1.getFirstName() + " " + c1.getLastName()).trim();
            String publicName = PublicNameFormatter.toPublicDisplayName(c1.getFirstName(), c1.getLastName());
            String club = ref1 != null && ref1.clubOrTeam() != null ? ref1.clubOrTeam() : "";
            obj.put("competitor1Id", c1.getId().toString());
            obj.put("competitor1Name", fullName);
            obj.set("red", buildCornerNode(c1.getId().toString(), publicName, club));
        } else {
            obj.set("red", buildCornerNode(null, fallback1, ""));
        }
        if (c2 != null) {
            String fullName = (c2.getFirstName() + " " + c2.getLastName()).trim();
            String publicName = PublicNameFormatter.toPublicDisplayName(c2.getFirstName(), c2.getLastName());
            String club = ref2 != null && ref2.clubOrTeam() != null ? ref2.clubOrTeam() : "";
            obj.put("competitor2Id", c2.getId().toString());
            obj.put("competitor2Name", fullName);
            obj.set("blue", buildCornerNode(c2.getId().toString(), publicName, club));
        } else {
            obj.set("blue", buildCornerNode(null, fallback2, ""));
        }
        if (winnerId != null) {
            obj.put("winnerId", winnerId.toString());
        }
        if (node != null) {
            obj.put("bracketSection", node.getSection().name());
            if (node.getRoundLabel() != null) obj.put("roundLabel", node.getRoundLabel());
            if (node.getPlaceholder1Label() != null) obj.put("placeholder1Label", node.getPlaceholder1Label());
            if (node.getPlaceholder2Label() != null) obj.put("placeholder2Label", node.getPlaceholder2Label());
            obj.put("nextMatchSlot", node.getNextMatchSlot());
            obj.put("loserNextMatchSlot", node.getLoserNextMatchSlot());
            obj.put("slot1Bye", node.isSlot1Bye());
            obj.put("slot2Bye", node.isSlot2Bye());
            obj.put("attemptNumber", node.getAttemptNumber());
        }
        return obj;
    }

    private ObjectNode buildCornerNode(String personId, String publicDisplayName, String club) {
        ObjectNode corner = objectMapper.createObjectNode();
        if (personId != null) {
            corner.put("personId", personId);
        }
        corner.put("publicDisplayName", publicDisplayName);
        corner.put("club", club != null ? club : "");
        corner.put("score", 0);
        corner.put("warnings", 0);
        return corner;
    }

    private JsonNode defaultClockStateJson(EventRules rules) {
        return effectiveRulesResolver.buildInitialClockStateJson(rules);
    }

    private static double extractSideScore(JsonNode participantsJson, String side) {
        if (participantsJson == null || !participantsJson.has(side)) return 0.0;
        JsonNode s = participantsJson.get(side);
        if (s.hasNonNull("adjustedScore")) return s.get("adjustedScore").asDouble(0.0);
        return s.path("score").asDouble(0.0);
    }

    private static Double extractNullableDouble(JsonNode node, String primary, String fallback) {
        if (node == null || !node.isObject()) return null;
        if (node.hasNonNull(primary)) return node.get(primary).asDouble();
        if (fallback != null && node.hasNonNull(fallback)) return node.get(fallback).asDouble();
        return null;
    }

    private static Long extractNullableLong(JsonNode node, String primary, String fallback) {
        if (node == null || !node.isObject()) return null;
        if (node.hasNonNull(primary)) return node.get(primary).asLong();
        if (fallback != null && node.hasNonNull(fallback)) return node.get(fallback).asLong();
        return null;
    }

    static int[] generateSeedArray(int size) {
        List<Integer> seeds = new ArrayList<>();
        seeds.add(1);
        int currentSize = 1;
        while (currentSize < size) {
            currentSize *= 2;
            List<Integer> next = new ArrayList<>(currentSize);
            for (int s : seeds) {
                next.add(s);
                next.add(currentSize + 1 - s);
            }
            seeds = next;
        }
        return seeds.stream().mapToInt(Integer::intValue).toArray();
    }
}
