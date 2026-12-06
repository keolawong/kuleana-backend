package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Port of Ringside BracketService adapted to Kuleana's org-scoped DivisionRun,
 * CompetitorEntry, and MatchOrHeat entities.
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
    private final ObjectMapper objectMapper;

    @Transactional
    public List<DivisionRun> generateForTournament(UUID orgId, UUID tournamentId, boolean recreate) {
        List<TournamentModule> modules = moduleRepository
            .findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(tournamentId, orgId);
        List<DivisionRun> created = new ArrayList<>();
        for (TournamentModule module : modules) {
            created.addAll(generateForModule(orgId, module.getId(), recreate));
        }
        return created;
    }

    @Transactional
    public List<DivisionRun> generateForModule(UUID orgId, UUID moduleId, boolean recreate) {
        List<Division> divisions = divisionRepository.findByModuleIdAndOrgIdAndIsActiveTrueOrderByNameAsc(moduleId, orgId);
        List<DivisionRun> created = new ArrayList<>();
        for (Division division : divisions) {
            DivisionRun run = generateForDivision(orgId, division.getId(), recreate);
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
        if (!existing.isEmpty()) {
            if (!recreate) {
                return existing.get(0);
            }
            deactivateBrackets(orgId, existing);
        }

        List<Person> competitors = divisionService.getCompetitorsForDivision(orgId, divisionId);
        if (competitors.isEmpty()) {
            return null;
        }

        List<Person> seeded = seedCompetitorsBySchool(orgId, competitors);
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

        populateBracketEntriesAndMatches(orgId, bracket, seeded);
        return bracket;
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

        // Combined division safety: enforce lowest division's PSS/Hogu and combined name
        String combinedName = divisions.stream()
            .map(d -> d.getDisplayName() != null ? d.getDisplayName() : d.getName())
            .collect(Collectors.joining(" + "));

        List<Person> seeded = seedCompetitorsBySchool(orgId, new ArrayList<>(uniqueCompetitors.values()));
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

        populateBracketEntriesAndMatches(orgId, bracket, seeded);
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

        populateBracketEntriesAndMatches(orgId, bracket, ordered);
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
            populateBracketEntriesAndMatches(orgId, poolRun, pools.get(i));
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

        populateBracketEntriesAndMatches(orgId, bracket, ordered);
        bracket.setUpdatedAtUtc(Instant.now());
        return divisionRunRepository.save(bracket);
    }

    private void deactivateBrackets(UUID orgId, List<DivisionRun> brackets) {
        for (DivisionRun b : brackets) {
            b.setActive(false);
            b.setStatus("CANCELED");
            b.setUpdatedAtUtc(Instant.now());
            divisionRunRepository.save(b);

            List<MatchOrHeat> matches = matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(b.getId());
            for (MatchOrHeat m : matches) {
                m.setStatus("CANCELED");
                m.setUpdatedAtUtc(Instant.now());
                matchOrHeatRepository.save(m);
            }
        }
    }

    List<Person> seedCompetitorsBySchool(UUID orgId, List<Person> competitors) {
        Map<UUID, School> schoolMap = schoolRepository.findByOrgIdOrderByNameAsc(orgId).stream()
            .collect(Collectors.toMap(School::getId, Function.identity()));

        Map<String, List<Person>> groups = new LinkedHashMap<>();
        for (Person p : competitors) {
            String key = p.getSchoolId() != null ? p.getSchoolId().toString() : "NONE_" + p.getId();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(p);
        }

        List<Map.Entry<String, List<Person>>> sortedGroups = new ArrayList<>(groups.entrySet());
        sortedGroups.sort((a, b) -> {
            int sizeCmp = Integer.compare(b.getValue().size(), a.getValue().size());
            if (sizeCmp != 0) return sizeCmp;
            School sa = a.getValue().get(0).getSchoolId() != null ? schoolMap.get(a.getValue().get(0).getSchoolId()) : null;
            School sb = b.getValue().get(0).getSchoolId() != null ? schoolMap.get(b.getValue().get(0).getSchoolId()) : null;
            String cityA = sa != null && sa.getCity() != null ? sa.getCity() : "";
            String cityB = sb != null && sb.getCity() != null ? sb.getCity() : "";
            int cityCmp = cityA.compareToIgnoreCase(cityB);
            if (cityCmp != 0) return cityCmp;
            String nameA = sa != null && sa.getName() != null ? sa.getName() : "";
            String nameB = sb != null && sb.getName() != null ? sb.getName() : "";
            return nameA.compareToIgnoreCase(nameB);
        });

        List<Person> result = new ArrayList<>();
        for (Map.Entry<String, List<Person>> entry : sortedGroups) {
            List<Person> group = new ArrayList<>(entry.getValue());
            Collections.shuffle(group);
            result.addAll(group);
        }
        return result;
    }

    private void populateBracketEntriesAndMatches(UUID orgId, DivisionRun bracket, List<Person> orderedCompetitors) {
        Map<UUID, School> schoolMap = schoolRepository.findByOrgIdOrderByNameAsc(orgId).stream()
            .collect(Collectors.toMap(School::getId, Function.identity()));

        for (int i = 0; i < orderedCompetitors.size(); i++) {
            Person p = orderedCompetitors.get(i);
            School school = p.getSchoolId() != null ? schoolMap.get(p.getSchoolId()) : null;
            String fullName = p.getFirstName() + " " + p.getLastName();
            competitorEntryRepository.save(CompetitorEntry.builder()
                .orgId(orgId)
                .divisionRunId(bracket.getId())
                .personId(p.getId())
                .sourceSubmissionId(p.getSourceSubmissionId())
                .competitorNumber(i + 1)
                .displayName(fullName)
                .publicDisplayName(fullName)
                .clubOrTeam(school != null ? (school.getDisplayName() != null ? school.getDisplayName() : school.getName()) : null)
                .seed(i + 1)
                .status("CHECKED_IN")
                .build());
        }

        if ("SCORED".equalsIgnoreCase(bracket.getBracketType()) || orderedCompetitors.isEmpty()) {
            return;
        }

        int n = orderedCompetitors.size();
        int p = 2;
        while (p < n) {
            p *= 2;
        }
        int totalRounds = (int) (Math.log(p) / Math.log(2));
        int[] seedPositions = generateSeedArray(p);

        Person[] slots = new Person[p];
        for (int i = 0; i < p; i++) {
            int seedIdx = seedPositions[i] - 1;
            slots[i] = seedIdx < n ? orderedCompetitors.get(seedIdx) : null;
        }

        List<MatchOrHeat> currentRound = new ArrayList<>();
        int matchOrder = 1;
        int pos = 1;
        for (int i = 0; i < p; i += 2) {
            Person c1 = slots[i];
            Person c2 = slots[i + 1];
            boolean isBye = (c1 == null || c2 == null);
            UUID winnerId = isBye ? (c1 != null ? c1.getId() : (c2 != null ? c2.getId() : null)) : null;

            MatchOrHeat m = matchOrHeatRepository.save(MatchOrHeat.builder()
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
            currentRound.add(m);
            pos++;
        }

        for (int r = 2; r <= totalRounds; r++) {
            List<MatchOrHeat> nextRound = new ArrayList<>();
            pos = 1;
            for (int i = 0; i < currentRound.size(); i += 2) {
                MatchOrHeat pm1 = currentRound.get(i);
                MatchOrHeat pm2 = currentRound.get(i + 1);

                UUID c1Id = pm1.getWinnerPersonId();
                UUID c2Id = pm2.getWinnerPersonId();
                boolean pm1DeadBye = "BYE".equals(pm1.getStatus()) && c1Id == null;
                boolean pm2DeadBye = "BYE".equals(pm2.getStatus()) && c2Id == null;
                boolean isBye = pm1DeadBye || pm2DeadBye;
                UUID winnerId = isBye ? (c1Id != null ? c1Id : c2Id) : null;

                Person c1 = c1Id != null ? orderedCompetitors.stream().filter(x -> x.getId().equals(c1Id)).findFirst().orElse(null) : null;
                Person c2 = c2Id != null ? orderedCompetitors.stream().filter(x -> x.getId().equals(c2Id)).findFirst().orElse(null) : null;

                MatchOrHeat m = matchOrHeatRepository.save(MatchOrHeat.builder()
                    .orgId(orgId)
                    .divisionRunId(bracket.getId())
                    .roundNumber(r)
                    .positionInRound(pos)
                    .parentMatch1Id(pm1.getId())
                    .parentMatch2Id(pm2.getId())
                    .competitor1PersonId(c1Id)
                    .competitor2PersonId(c2Id)
                    .winnerPersonId(winnerId)
                    .status(isBye ? "BYE" : "PENDING")
                    .matchOrder(matchOrder++)
                    .matchIdentifier("R" + r + "-M" + pos)
                    .participantsJson(buildParticipantsJson(c1, c2, winnerId, false))
                    .clockStateJson(defaultClockStateJson())
                    .build());

                pm1.setNextMatchId(m.getId());
                pm2.setNextMatchId(m.getId());
                matchOrHeatRepository.save(pm1);
                matchOrHeatRepository.save(pm2);

                nextRound.add(m);
                pos++;
            }
            currentRound = nextRound;
        }
    }

    private ObjectNode buildParticipantsJson(Person c1, Person c2, UUID winnerId, boolean isRound1) {
        ObjectNode node = objectMapper.createObjectNode();
        String fallback = isRound1 ? "BYE" : "TBD";
        if (c1 != null) {
            String fullName = c1.getFirstName() + " " + c1.getLastName();
            node.put("competitor1Id", c1.getId().toString());
            node.put("competitor1Name", fullName);
            node.set("red", buildCornerNode(c1.getId().toString(), fullName));
        } else {
            node.set("red", buildCornerNode(null, fallback));
        }
        if (c2 != null) {
            String fullName = c2.getFirstName() + " " + c2.getLastName();
            node.put("competitor2Id", c2.getId().toString());
            node.put("competitor2Name", fullName);
            node.set("blue", buildCornerNode(c2.getId().toString(), fullName));
        } else {
            node.set("blue", buildCornerNode(null, fallback));
        }
        if (winnerId != null) {
            node.put("winnerId", winnerId.toString());
        }
        return node;
    }

    private ObjectNode buildCornerNode(String personId, String displayName) {
        ObjectNode corner = objectMapper.createObjectNode();
        if (personId != null) {
            corner.put("personId", personId);
        }
        corner.put("publicDisplayName", displayName);
        corner.put("club", "");
        corner.put("score", 0);
        corner.put("warnings", 0);
        return corner;
    }

    private tools.jackson.databind.JsonNode defaultClockStateJson() {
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
