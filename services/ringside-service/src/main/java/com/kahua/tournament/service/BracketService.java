package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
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
    private final DivisionService divisionService;
    private final BracketSeedingEngine bracketSeedingEngine;
    private final BracketAuditLogRepository bracketAuditLogRepository;
    private final PendingRosterChangeRepository pendingRosterChangeRepository;
    private final TournamentSseService sseService;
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
        List<Person> candidates = divisionService.loadEligibleModuleCandidates(orgId, module, ctx.excludedCoachPersonIds());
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
                candidates,
                recreate,
                schoolMap,
                ctx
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
        DivisionService.MatchingContext ctx = divisionService.buildMatchingContext(orgId, module.getTournamentId());
        List<Person> candidates = divisionService.loadEligibleModuleCandidates(orgId, module, ctx.excludedCoachPersonIds());
        return generateForDivisionInternal(orgId, module, division, existing, candidates, recreate, schoolMap, ctx);
    }

    private DivisionRun generateForDivisionInternal(
        UUID orgId,
        TournamentModule module,
        Division division,
        List<DivisionRun> existing,
        List<Person> moduleCandidates,
        boolean recreate,
        Map<UUID, School> schoolMap,
        DivisionService.MatchingContext ctx
    ) {
        if (!existing.isEmpty()) {
            if (!recreate) {
                return existing.get(0);
            }
            deactivateBrackets(orgId, existing);
        }

        List<Person> competitors = divisionService.matchCandidatesForDivision(orgId, division, moduleCandidates, ctx);
        if (competitors.isEmpty()) {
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
        return bracket;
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
            DivisionService.MatchingContext ctx = ctxByTournament.computeIfAbsent(
                tournamentId,
                tId -> divisionService.buildMatchingContext(orgId, tId)
            );
            List<Person> candidates = divisionService.loadEligibleModuleCandidates(orgId, module, ctx.excludedCoachPersonIds());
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

                List<Person> matched = divisionService.matchCandidatesForDivision(orgId, div, candidates, ctx);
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
        return divisionRunRepository.save(bracket);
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

    private void populateBracketEntriesAndMatches(
        UUID orgId,
        DivisionRun bracket,
        List<Person> orderedCompetitors,
        List<Person> round1Slots,
        Map<UUID, School> schoolMap
    ) {
        List<CompetitorEntry> entriesToSave = new ArrayList<>(orderedCompetitors.size());
        for (int i = 0; i < orderedCompetitors.size(); i++) {
            Person p = orderedCompetitors.get(i);
            School school = p.getSchoolId() != null ? schoolMap.get(p.getSchoolId()) : null;
            String fullName = (p.getFirstName() + " " + p.getLastName()).trim();
            String publicName = PublicNameFormatter.toPublicDisplayName(p.getFirstName(), p.getLastName());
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
                .clubOrTeam(school != null ? (school.getDisplayName() != null ? school.getDisplayName() : school.getName()) : null)
                .city(city)
                .state(state)
                .seed(i + 1)
                .status("CHECKED_IN")
                .build());
        }
        competitorEntryRepository.saveAll(entriesToSave);

        if ("SCORED".equalsIgnoreCase(bracket.getBracketType()) || orderedCompetitors.size() < 2) {
            return;
        }

        int slotCount = round1Slots.size();
        int totalRounds = (int) (Math.log(slotCount) / Math.log(2));

        List<MatchOrHeat> round1ToSave = new ArrayList<>(slotCount / 2);
        int matchOrder = 1;
        int pos = 1;
        for (int i = 0; i < slotCount; i += 2) {
            Person c1 = round1Slots.get(i);
            Person c2 = round1Slots.get(i + 1);
            boolean isBye = (c1 == null || c2 == null);
            UUID winnerId = isBye ? (c1 != null ? c1.getId() : (c2 != null ? c2.getId() : null)) : null;

            round1ToSave.add(MatchOrHeat.builder()
                .orgId(orgId)
                .divisionRunId(bracket.getId())
                .roundNumber(1)
                .positionInRound(pos)
                .competitor1PersonId(c1 != null ? c1.getId() : null)
                .competitor2PersonId(c2 != null ? c2.getId() : null)
                .winnerPersonId(winnerId)
                .status(isBye ? "BYE" : "PENDING")
                .matchOrder(matchOrder++)
                .matchIdentifier("R1-M" + pos)
                .participantsJson(buildParticipantsJson(c1, c2, winnerId, true))
                .clockStateJson(defaultClockStateJson())
                .build());
            pos++;
        }
        List<MatchOrHeat> currentRound = matchOrHeatRepository.saveAll(round1ToSave);

        Map<UUID, Person> orderedById = orderedCompetitors.stream()
            .collect(Collectors.toMap(Person::getId, Function.identity(), (a, b) -> a));

        for (int r = 2; r <= totalRounds; r++) {
            List<MatchOrHeat> nextRoundToSave = new ArrayList<>(currentRound.size() / 2);
            pos = 1;
            for (int i = 0; i < currentRound.size(); i += 2) {
                MatchOrHeat pm1 = currentRound.get(i);
                MatchOrHeat pm2 = currentRound.get(i + 1);

                UUID c1Id = pm1.getWinnerPersonId();
                UUID c2Id = pm2.getWinnerPersonId();
                Person c1 = c1Id != null ? orderedById.get(c1Id) : null;
                Person c2 = c2Id != null ? orderedById.get(c2Id) : null;

                nextRoundToSave.add(MatchOrHeat.builder()
                    .orgId(orgId)
                    .divisionRunId(bracket.getId())
                    .roundNumber(r)
                    .positionInRound(pos)
                    .parentMatch1Id(pm1.getId())
                    .parentMatch2Id(pm2.getId())
                    .competitor1PersonId(c1Id)
                    .competitor2PersonId(c2Id)
                    .status("PENDING")
                    .matchOrder(matchOrder++)
                    .matchIdentifier("R" + r + "-M" + pos)
                    .participantsJson(buildParticipantsJson(c1, c2, null, false))
                    .clockStateJson(defaultClockStateJson())
                    .build());
                pos++;
            }
            List<MatchOrHeat> savedNextRound = matchOrHeatRepository.saveAll(nextRoundToSave);

            List<MatchOrHeat> parentsToUpdate = new ArrayList<>(currentRound.size());
            for (int i = 0; i < savedNextRound.size(); i++) {
                MatchOrHeat nextMatch = savedNextRound.get(i);
                MatchOrHeat pm1 = currentRound.get(i * 2);
                MatchOrHeat pm2 = currentRound.get(i * 2 + 1);
                pm1.setNextMatchId(nextMatch.getId());
                pm2.setNextMatchId(nextMatch.getId());
                parentsToUpdate.add(pm1);
                parentsToUpdate.add(pm2);
            }
            matchOrHeatRepository.saveAll(parentsToUpdate);

            currentRound = savedNextRound;
        }
    }

    private ObjectNode buildParticipantsJson(Person c1, Person c2, UUID winnerId, boolean isRound1) {
        ObjectNode node = objectMapper.createObjectNode();
        String fallback = isRound1 ? "BYE" : "TBD";
        if (c1 != null) {
            String fullName = (c1.getFirstName() + " " + c1.getLastName()).trim();
            String publicName = PublicNameFormatter.toPublicDisplayName(c1.getFirstName(), c1.getLastName());
            node.put("competitor1Id", c1.getId().toString());
            node.put("competitor1Name", fullName);
            node.set("red", buildCornerNode(c1.getId().toString(), publicName));
        } else {
            node.set("red", buildCornerNode(null, fallback));
        }
        if (c2 != null) {
            String fullName = (c2.getFirstName() + " " + c2.getLastName()).trim();
            String publicName = PublicNameFormatter.toPublicDisplayName(c2.getFirstName(), c2.getLastName());
            node.put("competitor2Id", c2.getId().toString());
            node.put("competitor2Name", fullName);
            node.set("blue", buildCornerNode(c2.getId().toString(), publicName));
        } else {
            node.set("blue", buildCornerNode(null, fallback));
        }
        if (winnerId != null) {
            node.put("winnerId", winnerId.toString());
        }
        return node;
    }

    private ObjectNode buildCornerNode(String personId, String publicDisplayName) {
        ObjectNode corner = objectMapper.createObjectNode();
        if (personId != null) {
            corner.put("personId", personId);
        }
        corner.put("publicDisplayName", publicDisplayName);
        corner.put("club", "");
        corner.put("score", 0);
        corner.put("warnings", 0);
        return corner;
    }

    private JsonNode defaultClockStateJson() {
        return objectMapper.valueToTree(Map.of(
            "clockStatus", "PAUSED",
            "remainingMs", 120000,
            "round", 1,
            "totalRounds", 2
        ));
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
