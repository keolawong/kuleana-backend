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

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DivisionAssignmentService {

    public static final List<String> ACTIVE_BRACKET_STATUSES = List.of(
        DivisionAssignment.STATUS_ASSIGNED,
        DivisionAssignment.STATUS_MANUAL_OVERRIDE
    );

    private final DivisionAssignmentRepository assignmentRepository;
    private final TournamentRepository tournamentRepository;
    private final TournamentModuleRepository moduleRepository;
    private final DivisionRepository divisionRepository;
    private final ModuleCompetitorRepository moduleCompetitorRepository;
    private final PersonRepository personRepository;
    private final RankRepository rankRepository;
    private final TournamentCollectionItemRepository collectionItemRepository;
    private final DivisionService divisionService;
    private final ObjectMapper objectMapper;

    public record AssignmentCountsDto(
        int total,
        int assigned,
        int manualOverride,
        int unmatched,
        int conflict
    ) {}

    public record CandidateDivisionDto(
        UUID id,
        String name
    ) {}

    public record AssignmentItemDto(
        UUID id,
        UUID orgId,
        UUID tournamentId,
        UUID moduleId,
        String moduleName,
        UUID personId,
        String personName,
        String firstName,
        String lastName,
        String dateOfBirth,
        Double weight,
        Double height,
        UUID genderItemId,
        String genderLabel,
        UUID rankId,
        String rankLabel,
        UUID divisionId,
        String divisionName,
        String status,
        List<CandidateDivisionDto> candidateDivisions,
        List<UUID> candidateDivisionIds,
        List<String> missingFields,
        String reason,
        UUID assignedBy,
        Instant updatedAtUtc
    ) {}

    public record AssignmentListResponse(
        AssignmentCountsDto counts,
        List<AssignmentItemDto> items
    ) {}

    public record AutoAssignResponse(
        AssignmentCountsDto counts,
        boolean resetOverrides
    ) {}

    @Transactional
    public AutoAssignResponse autoAssignTournament(UUID orgId, UUID tournamentId, boolean resetOverrides, UUID actorId) {
        tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tournament not found"));

        List<TournamentModule> modules = moduleRepository
            .findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(tournamentId, orgId);
        if (modules.isEmpty()) {
            return new AutoAssignResponse(new AssignmentCountsDto(0, 0, 0, 0, 0), resetOverrides);
        }

        DivisionService.MatchingContext ctx = divisionService.buildMatchingContext(orgId, tournamentId);
        Map<String, DivisionAssignment> existingByKey = assignmentRepository
            .findByOrgIdAndTournamentId(orgId, tournamentId)
            .stream()
            .collect(Collectors.toMap(
                a -> keyOf(a.getModuleId(), a.getPersonId()),
                Function.identity(),
                (a, b) -> a
            ));

        List<DivisionAssignment> toSave = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        Instant now = Instant.now();

        for (TournamentModule module : modules) {
            List<Division> divisions = divisionRepository
                .findByModuleIdAndOrgIdAndIsActiveTrueOrderByNameAsc(module.getId(), orgId);
            List<Person> candidates = divisionService.loadEligibleModuleCandidates(
                orgId, module, ctx.excludedCoachPersonIds());
            if (candidates.isEmpty()) {
                continue;
            }
            for (Person person : candidates) {
                String key = keyOf(module.getId(), person.getId());
                seenKeys.add(key);
                DivisionAssignment existing = existingByKey.get(key);
                if (existing != null
                        && DivisionAssignment.STATUS_MANUAL_OVERRIDE.equals(existing.getStatus())
                        && !resetOverrides) {
                    continue;
                }
                DivisionAssignment updated = evaluateAndApply(
                    orgId, tournamentId, module.getId(), person, divisions, ctx, existing, actorId, now);
                toSave.add(updated);
            }
        }

        if (!toSave.isEmpty()) {
            assignmentRepository.saveAll(toSave);
        }

        List<DivisionAssignment> allCurrent = assignmentRepository.findByOrgIdAndTournamentId(orgId, tournamentId);
        return new AutoAssignResponse(computeCounts(allCurrent), resetOverrides);
    }

    @Transactional
    public void evaluateAndUpsertForPersonInModule(UUID orgId, UUID tournamentId, UUID moduleId, UUID personId, UUID actorId) {
        if (orgId == null || tournamentId == null || moduleId == null || personId == null) {
            return;
        }
        DivisionAssignment existing = assignmentRepository
            .findByOrgIdAndTournamentIdAndModuleIdAndPersonId(orgId, tournamentId, moduleId, personId)
            .orElse(null);
        if (existing != null && DivisionAssignment.STATUS_MANUAL_OVERRIDE.equals(existing.getStatus())) {
            return;
        }
        Person person = personRepository.findByIdAndOrgId(personId, orgId).orElse(null);
        if (person == null || !person.isActive()) {
            return;
        }
        DivisionService.MatchingContext ctx = divisionService.buildMatchingContext(orgId, tournamentId);
        if (ctx.excludedCoachPersonIds().contains(personId)) {
            return;
        }
        List<Division> divisions = divisionRepository
            .findByModuleIdAndOrgIdAndIsActiveTrueOrderByNameAsc(moduleId, orgId);
        DivisionAssignment updated = evaluateAndApply(
            orgId, tournamentId, moduleId, person, divisions, ctx, existing, actorId, Instant.now());
        assignmentRepository.save(updated);
    }

    @Transactional
    public void reevaluateNonOverriddenForPerson(UUID orgId, UUID personId, UUID actorId) {
        List<DivisionAssignment> existingAssignments = assignmentRepository.findByOrgIdAndPersonId(orgId, personId);
        if (existingAssignments.isEmpty()) {
            return;
        }
        Person person = personRepository.findByIdAndOrgId(personId, orgId).orElse(null);
        if (person == null || !person.isActive()) {
            return;
        }
        Map<UUID, DivisionService.MatchingContext> ctxByTournament = new HashMap<>();
        Map<UUID, List<Division>> divsByModule = new HashMap<>();
        List<DivisionAssignment> toSave = new ArrayList<>();
        Instant now = Instant.now();

        for (DivisionAssignment existing : existingAssignments) {
            if (DivisionAssignment.STATUS_MANUAL_OVERRIDE.equals(existing.getStatus())) {
                continue;
            }
            DivisionService.MatchingContext ctx = ctxByTournament.computeIfAbsent(
                existing.getTournamentId(),
                tId -> divisionService.buildMatchingContext(orgId, tId)
            );
            if (ctx.excludedCoachPersonIds().contains(personId)) {
                continue;
            }
            List<Division> divisions = divsByModule.computeIfAbsent(
                existing.getModuleId(),
                mId -> divisionRepository.findByModuleIdAndOrgIdAndIsActiveTrueOrderByNameAsc(mId, orgId)
            );
            toSave.add(evaluateAndApply(
                orgId, existing.getTournamentId(), existing.getModuleId(),
                person, divisions, ctx, existing, actorId, now
            ));
        }

        if (!toSave.isEmpty()) {
            assignmentRepository.saveAll(toSave);
        }
    }

    @Transactional(readOnly = true)
    public AssignmentListResponse listAssignments(UUID orgId, UUID tournamentId, String status, UUID moduleId, String q) {
        tournamentRepository.findByIdAndOrgId(tournamentId, orgId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tournament not found"));

        List<DivisionAssignment> allForTournament = assignmentRepository.findByOrgIdAndTournamentId(orgId, tournamentId);
        AssignmentCountsDto counts = computeCounts(allForTournament);

        String normalizedStatus = status != null && !status.isBlank() ? status.trim().toUpperCase(Locale.ROOT) : null;
        List<DivisionAssignment> filtered = allForTournament.stream()
            .filter(a -> normalizedStatus == null || normalizedStatus.equals(a.getStatus()))
            .filter(a -> moduleId == null || moduleId.equals(a.getModuleId()))
            .toList();

        List<AssignmentItemDto> items = enrichAssignments(orgId, tournamentId, filtered);
        if (q != null && !q.isBlank()) {
            String needle = q.trim().toLowerCase(Locale.ROOT);
            items = items.stream()
                .filter(i -> containsIgnoreCase(i.personName(), needle)
                    || containsIgnoreCase(i.moduleName(), needle)
                    || containsIgnoreCase(i.divisionName(), needle)
                    || containsIgnoreCase(i.reason(), needle))
                .toList();
        }
        items = items.stream()
            .sorted(Comparator.comparing(AssignmentItemDto::moduleName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                .thenComparing(AssignmentItemDto::personName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
            .toList();

        return new AssignmentListResponse(counts, items);
    }

    @Transactional
    public AssignmentItemDto overrideAssignment(
        UUID orgId,
        UUID tournamentId,
        UUID assignmentId,
        UUID divisionId,
        String reason,
        UUID actorId
    ) {
        DivisionAssignment assignment = assignmentRepository.findByIdAndOrgId(assignmentId, orgId)
            .filter(a -> tournamentId.equals(a.getTournamentId()))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Division assignment not found"));

        if (divisionId != null) {
            Division div = divisionRepository.findByIdAndOrgId(divisionId, orgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Division not found"));
            if (!assignment.getModuleId().equals(div.getModuleId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Division does not belong to the assignment's event/module");
            }
            assignment.setDivisionId(div.getId());
            assignment.setStatus(DivisionAssignment.STATUS_MANUAL_OVERRIDE);
            assignment.setCandidateDivisionIdsJson(objectMapper.createArrayNode());
            assignment.setMissingFieldsJson(objectMapper.createArrayNode());
            assignment.setReason(reason != null && !reason.isBlank() ? reason.trim() : "Manual override");
        } else {
            assignment.setDivisionId(null);
            assignment.setStatus(DivisionAssignment.STATUS_UNMATCHED);
            assignment.setCandidateDivisionIdsJson(objectMapper.createArrayNode());
            assignment.setMissingFieldsJson(objectMapper.createArrayNode());
            assignment.setReason(reason != null && !reason.isBlank() ? reason.trim() : "Manually unassigned");
        }
        assignment.setAssignedBy(actorId);
        assignment.setUpdatedAtUtc(Instant.now());

        DivisionAssignment saved = assignmentRepository.save(assignment);
        return enrichAssignments(orgId, tournamentId, List.of(saved)).getFirst();
    }

    @Transactional(readOnly = true)
    public Map<UUID, List<Person>> getAssignedPersonsByDivisionForTournament(UUID orgId, UUID tournamentId) {
        List<DivisionAssignment> assigned = assignmentRepository
            .findByOrgIdAndTournamentIdAndStatusIn(orgId, tournamentId, ACTIVE_BRACKET_STATUSES);
        return mapAssignmentsToPersonsByDivision(orgId, assigned);
    }

    @Transactional(readOnly = true)
    public List<Person> getAssignedPersonsForDivision(UUID orgId, UUID tournamentId, UUID divisionId) {
        List<DivisionAssignment> assigned = assignmentRepository
            .findByOrgIdAndTournamentIdAndDivisionIdAndStatusIn(orgId, tournamentId, divisionId, ACTIVE_BRACKET_STATUSES);
        if (assigned.isEmpty()) {
            return List.of();
        }
        List<UUID> personIds = assigned.stream().map(DivisionAssignment::getPersonId).distinct().toList();
        return personRepository.findByIdInAndOrgId(personIds, orgId).stream()
            .filter(Person::isActive)
            .sorted(Comparator.comparing(Person::getLastName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                .thenComparing(Person::getFirstName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
            .toList();
    }

    private Map<UUID, List<Person>> mapAssignmentsToPersonsByDivision(UUID orgId, List<DivisionAssignment> assigned) {
        if (assigned.isEmpty()) {
            return Map.of();
        }
        List<UUID> personIds = assigned.stream().map(DivisionAssignment::getPersonId).distinct().toList();
        Map<UUID, Person> personMap = personRepository.findByIdInAndOrgId(personIds, orgId).stream()
            .filter(Person::isActive)
            .collect(Collectors.toMap(Person::getId, Function.identity(), (a, b) -> a));

        Map<UUID, List<Person>> byDivision = new HashMap<>();
        for (DivisionAssignment a : assigned) {
            if (a.getDivisionId() == null) continue;
            Person p = personMap.get(a.getPersonId());
            if (p != null) {
                byDivision.computeIfAbsent(a.getDivisionId(), k -> new ArrayList<>()).add(p);
            }
        }
        return byDivision;
    }

    private DivisionAssignment evaluateAndApply(
        UUID orgId,
        UUID tournamentId,
        UUID moduleId,
        Person person,
        List<Division> divisions,
        DivisionService.MatchingContext ctx,
        DivisionAssignment existing,
        UUID actorId,
        Instant now
    ) {
        DivisionService.MatchEvaluation eval = divisionService.evaluatePersonAgainstDivisions(orgId, person, divisions, ctx);
        DivisionAssignment target = existing != null ? existing : DivisionAssignment.builder()
            .orgId(orgId)
            .tournamentId(tournamentId)
            .moduleId(moduleId)
            .personId(person.getId())
            .createdAtUtc(now)
            .build();

        if (eval.matchedDivisions().size() == 1) {
            target.setDivisionId(eval.matchedDivisions().getFirst().getId());
            target.setStatus(DivisionAssignment.STATUS_ASSIGNED);
            target.setCandidateDivisionIdsJson(objectMapper.createArrayNode());
            target.setMissingFieldsJson(objectMapper.createArrayNode());
            target.setReason(null);
        } else if (eval.matchedDivisions().size() > 1) {
            ArrayNode candArr = objectMapper.createArrayNode();
            for (Division d : eval.matchedDivisions()) {
                candArr.add(d.getId().toString());
            }
            target.setDivisionId(null);
            target.setStatus(DivisionAssignment.STATUS_CONFLICT);
            target.setCandidateDivisionIdsJson(candArr);
            target.setMissingFieldsJson(objectMapper.createArrayNode());
            target.setReason(eval.reason());
        } else {
            ArrayNode missingArr = objectMapper.createArrayNode();
            for (String m : eval.missingFields()) {
                missingArr.add(m);
            }
            target.setDivisionId(null);
            target.setStatus(DivisionAssignment.STATUS_UNMATCHED);
            target.setCandidateDivisionIdsJson(objectMapper.createArrayNode());
            target.setMissingFieldsJson(missingArr);
            target.setReason(eval.reason());
        }
        target.setAssignedBy(actorId);
        target.setUpdatedAtUtc(now);
        return target;
    }

    private List<AssignmentItemDto> enrichAssignments(UUID orgId, UUID tournamentId, List<DivisionAssignment> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<UUID> personIds = rows.stream().map(DivisionAssignment::getPersonId).distinct().toList();
        Map<UUID, Person> personsById = personRepository.findByIdInAndOrgId(personIds, orgId).stream()
            .collect(Collectors.toMap(Person::getId, Function.identity(), (a, b) -> a));

        Map<UUID, TournamentModule> modulesById = moduleRepository
            .findByTournamentIdAndOrgIdOrderByNameAsc(tournamentId, orgId).stream()
            .collect(Collectors.toMap(TournamentModule::getId, Function.identity(), (a, b) -> a));

        Set<UUID> moduleIds = rows.stream().map(DivisionAssignment::getModuleId).collect(Collectors.toSet());
        Map<UUID, Division> divisionsById = moduleIds.isEmpty()
            ? Map.of()
            : divisionRepository.findByModuleIdInAndOrgIdAndIsActiveTrueOrderByNameAsc(new ArrayList<>(moduleIds), orgId)
                .stream()
                .collect(Collectors.toMap(Division::getId, Function.identity(), (a, b) -> a));

        Map<UUID, String> genderLabels = collectionItemRepository.findByOrgIdAndIsActiveTrue(orgId).stream()
            .collect(Collectors.toMap(
                TournamentCollectionItem::getId,
                ci -> ci.getDisplayText() != null ? ci.getDisplayText() : ci.getValueText(),
                (a, b) -> a
            ));
        Map<UUID, String> rankLabels = rankRepository.findByOrgIdAndIsActiveTrueOrderByDisplayOrderAsc(orgId).stream()
            .collect(Collectors.toMap(
                Rank::getId,
                r -> r.getDisplayText() != null ? r.getDisplayText() : r.getValueText(),
                (a, b) -> a
            ));

        List<AssignmentItemDto> result = new ArrayList<>(rows.size());
        for (DivisionAssignment a : rows) {
            Person p = personsById.get(a.getPersonId());
            TournamentModule m = modulesById.get(a.getModuleId());
            Division div = a.getDivisionId() != null ? divisionsById.get(a.getDivisionId()) : null;

            List<UUID> candIds = readUuidList(a.getCandidateDivisionIdsJson());
            List<CandidateDivisionDto> candDtos = candIds.stream()
                .map(id -> {
                    Division cd = divisionsById.get(id);
                    String name = cd != null ? (cd.getDisplayName() != null ? cd.getDisplayName() : cd.getName()) : id.toString();
                    return new CandidateDivisionDto(id, name);
                })
                .toList();

            List<String> missingFields = readStringList(a.getMissingFieldsJson());
            String firstName = p != null ? p.getFirstName() : null;
            String lastName = p != null ? p.getLastName() : null;
            String fullName = p != null
                ? ((p.getFirstName() != null ? p.getFirstName() : "") + " " + (p.getLastName() != null ? p.getLastName() : "")).trim()
                : a.getPersonId().toString();
            String moduleName = m != null ? (m.getDisplayName() != null ? m.getDisplayName() : m.getName()) : null;
            String divName = div != null ? (div.getDisplayName() != null ? div.getDisplayName() : div.getName()) : null;
            String genderLabel = p != null && p.getGenderItemId() != null ? genderLabels.get(p.getGenderItemId()) : null;
            String rankLabel = p != null && p.getRankId() != null ? rankLabels.get(p.getRankId()) : null;

            result.add(new AssignmentItemDto(
                a.getId(),
                a.getOrgId(),
                a.getTournamentId(),
                a.getModuleId(),
                moduleName,
                a.getPersonId(),
                fullName,
                firstName,
                lastName,
                p != null && p.getDateOfBirth() != null ? p.getDateOfBirth().toString() : null,
                p != null ? p.getWeight() : null,
                p != null ? p.getHeight() : null,
                p != null ? p.getGenderItemId() : null,
                genderLabel,
                p != null ? p.getRankId() : null,
                rankLabel,
                a.getDivisionId(),
                divName,
                a.getStatus(),
                candDtos,
                candIds,
                missingFields,
                a.getReason(),
                a.getAssignedBy(),
                a.getUpdatedAtUtc()
            ));
        }
        return result;
    }

    private static AssignmentCountsDto computeCounts(List<DivisionAssignment> rows) {
        int assigned = 0;
        int manualOverride = 0;
        int unmatched = 0;
        int conflict = 0;
        for (DivisionAssignment a : rows) {
            switch (a.getStatus()) {
                case DivisionAssignment.STATUS_ASSIGNED -> assigned++;
                case DivisionAssignment.STATUS_MANUAL_OVERRIDE -> manualOverride++;
                case DivisionAssignment.STATUS_UNMATCHED -> unmatched++;
                case DivisionAssignment.STATUS_CONFLICT -> conflict++;
                default -> { }
            }
        }
        return new AssignmentCountsDto(rows.size(), assigned, manualOverride, unmatched, conflict);
    }

    private static List<UUID> readUuidList(JsonNode node) {
        if (node == null || !node.isArray()) return List.of();
        List<UUID> out = new ArrayList<>();
        for (JsonNode n : node) {
            if (n != null && !n.isNull()) {
                try {
                    out.add(UUID.fromString(n.asString("").trim()));
                } catch (IllegalArgumentException ignored) { }
            }
        }
        return out;
    }

    private static List<String> readStringList(JsonNode node) {
        if (node == null || !node.isArray()) return List.of();
        List<String> out = new ArrayList<>();
        for (JsonNode n : node) {
            if (n != null && !n.isNull()) {
                String s = n.asString("").trim();
                if (!s.isEmpty()) out.add(s);
            }
        }
        return out;
    }

    private static boolean containsIgnoreCase(String value, String lowerNeedle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(lowerNeedle);
    }

    private static String keyOf(UUID moduleId, UUID personId) {
        return moduleId + ":" + personId;
    }
}
