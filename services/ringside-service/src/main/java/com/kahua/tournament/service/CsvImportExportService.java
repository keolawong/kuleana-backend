package com.kahua.tournament.service;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CsvImportExportService {

    private final PersonRepository personRepository;
    private final SchoolRepository schoolRepository;
    private final RankRepository rankRepository;
    private final RankGroupRepository rankGroupRepository;
    private final TournamentCollectionRepository collectionRepository;
    private final TournamentCollectionItemRepository collectionItemRepository;
    private final TournamentModuleRepository moduleRepository;
    private final ModuleCompetitorRepository moduleCompetitorRepository;
    private final DivisionRepository divisionRepository;
    private final TournamentRoleRepository roleRepository;
    private final PersonRoleRepository personRoleRepository;
    private final DivisionRunRepository divisionRunRepository;
    private final BracketResultRepository bracketResultRepository;
    private final ReferenceSeedService referenceSeedService;

    public static String personTemplateCsv() {
        return "first_name,last_name,email,membership_id,dob,weight,height,gender,rank,school,modules\n"
            + "Jane,Doe,jane@example.com,M1001,2014-05-12,85.5,54,Female,Blue Belt,Takai Mine Karate,Sparring|Forms\n";
    }

    public static String divisionTemplateCsv() {
        return "module_display_name,rank_group_display_name,gender_display_text,min_age,max_age,min_weight,max_weight,min_height,max_height,pss,hogu\n"
            + "Sparring,Intermediate,Female,10,11,70,90,,,3,3\n";
    }

    public static String resultsTemplateCsv() {
        return "bracket_id,person_id,placement\n";
    }

    @Transactional
    public Map<String, Object> importPersonsCsv(UUID orgId, UUID tournamentId, InputStream csvStream) throws IOException {
        referenceSeedService.ensureOrgDefaults(orgId);
        TournamentCollection genderCol = collectionRepository.findByOrgIdAndNameAndTournamentIdIsNull(orgId, "gender")
            .orElseThrow(() -> new IllegalStateException("Gender collection missing"));
        TournamentRole athleteRole = roleRepository.findByOrgIdAndNameIgnoreCase(orgId, "ATHLETE")
            .orElseThrow(() -> new IllegalStateException("ATHLETE role missing"));

        int imported = 0;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(csvStream, StandardCharsets.UTF_8))) {
            String header = reader.readLine();
            if (header == null) {
                return Map.of("imported", 0);
            }
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                String[] cols = parseCsvLine(line);
                if (cols.length < 2) continue;

                String firstName = col(cols, 0);
                String lastName = col(cols, 1);
                if (firstName.isEmpty() || lastName.isEmpty()) continue;

                String email = nullIfBlank(col(cols, 2));
                String membershipId = nullIfBlank(col(cols, 3));
                LocalDate dob = parseDate(col(cols, 4));
                Double weight = parseDouble(col(cols, 5));
                Double height = parseDouble(col(cols, 6));
                String genderText = nullIfBlank(col(cols, 7));
                String rankText = nullIfBlank(col(cols, 8));
                String schoolName = nullIfBlank(col(cols, 9));
                String modulesPipe = nullIfBlank(col(cols, 10));

                UUID genderId = genderText == null ? null : collectionItemRepository
                    .findByCollectionIdAndOrgIdAndDisplayTextIgnoreCase(genderCol.getId(), orgId, genderText)
                    .map(TournamentCollectionItem::getId)
                    .orElse(null);

                UUID rankId = rankText == null ? null : rankRepository
                    .findByOrgIdAndDisplayTextIgnoreCase(orgId, rankText)
                    .orElseGet(() -> rankRepository.save(Rank.builder()
                        .orgId(orgId).displayText(rankText).valueText(rankText).displayOrder(99).build()))
                    .getId();

                UUID schoolId = schoolName == null ? null : schoolRepository
                    .findByOrgIdAndNameIgnoreCase(orgId, schoolName)
                    .orElseGet(() -> schoolRepository.save(School.builder()
                        .orgId(orgId).name(schoolName).displayName(schoolName).build()))
                    .getId();

                Person person = personRepository.save(Person.builder()
                    .orgId(orgId)
                    .firstName(firstName)
                    .lastName(lastName)
                    .email(email)
                    .membershipId(membershipId)
                    .dateOfBirth(dob)
                    .weight(weight)
                    .height(height)
                    .genderItemId(genderId)
                    .rankId(rankId)
                    .schoolId(schoolId)
                    .build());

                personRoleRepository.findByPersonIdAndTournamentIdAndRoleIdAndOrgId(person.getId(), tournamentId, athleteRole.getId(), orgId)
                    .orElseGet(() -> personRoleRepository.save(PersonRole.builder()
                        .orgId(orgId).personId(person.getId()).tournamentId(tournamentId).roleId(athleteRole.getId()).build()));

                if (modulesPipe != null) {
                    for (String modNameRaw : modulesPipe.split("\\|")) {
                        String modName = modNameRaw.trim();
                        if (modName.isEmpty()) continue;
                        TournamentModule mod = moduleRepository
                            .findByTournamentIdAndOrgIdAndDisplayNameIgnoreCase(tournamentId, orgId, modName)
                            .orElseGet(() -> moduleRepository.save(TournamentModule.builder()
                                .orgId(orgId).tournamentId(tournamentId).name(modName).displayName(modName).build()));
                        moduleCompetitorRepository.findByModuleIdAndPersonIdAndOrgId(mod.getId(), person.getId(), orgId)
                            .orElseGet(() -> moduleCompetitorRepository.save(ModuleCompetitor.builder()
                                .orgId(orgId).moduleId(mod.getId()).personId(person.getId()).build()));
                    }
                }
                imported++;
            }
        }
        return Map.of("imported", imported);
    }

    @Transactional
    public Map<String, Object> importDivisionsCsv(UUID orgId, UUID tournamentId, InputStream csvStream) throws IOException {
        TournamentCollection genderCol = collectionRepository.findByOrgIdAndNameAndTournamentIdIsNull(orgId, "gender")
            .orElseThrow(() -> new IllegalStateException("Gender collection missing; seed defaults first"));
        int imported = 0;

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(csvStream, StandardCharsets.UTF_8))) {
            String header = reader.readLine();
            if (header == null) return Map.of("imported", 0);

            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                String[] cols = parseCsvLine(line);
                if (cols.length < 3) continue;

                String modName = col(cols, 0);
                String rgName = col(cols, 1);
                String genderName = col(cols, 2);

                TournamentModule mod = moduleRepository
                    .findByTournamentIdAndOrgIdAndDisplayNameIgnoreCase(tournamentId, orgId, modName)
                    .orElseThrow(() -> new IllegalArgumentException("Module not found: " + modName));
                RankGroup rg = rankGroupRepository
                    .findByTournamentIdAndOrgIdAndDisplayNameIgnoreCase(tournamentId, orgId, rgName)
                    .orElseThrow(() -> new IllegalArgumentException("RankGroup not found: " + rgName));
                TournamentCollectionItem gender = collectionItemRepository
                    .findByCollectionIdAndOrgIdAndDisplayTextIgnoreCase(genderCol.getId(), orgId, genderName)
                    .orElseThrow(() -> new IllegalArgumentException("Gender not found: " + genderName));

                Integer minAge = parseInt(col(cols, 3));
                Integer maxAge = parseInt(col(cols, 4));
                BigDecimal minW = parseDecimal(col(cols, 5));
                BigDecimal maxW = parseDecimal(col(cols, 6));
                BigDecimal minH = parseDecimal(col(cols, 7));
                BigDecimal maxH = parseDecimal(col(cols, 8));
                Integer pss = parseInt(col(cols, 9));
                Integer hogu = parseInt(col(cols, 10));

                String divName = modName + " - " + rgName + " - " + genderName
                    + (minAge != null || maxAge != null ? " (" + (minAge != null ? minAge : "0") + "-" + (maxAge != null ? maxAge : "99") + ")" : "");

                divisionRepository.save(Division.builder()
                    .orgId(orgId).moduleId(mod.getId()).rankGroupId(rg.getId()).genderItemId(gender.getId())
                    .name(divName).displayName(divName)
                    .minAge(minAge).maxAge(maxAge).minWeight(minW).maxWeight(maxW)
                    .minHeight(minH).maxHeight(maxH).pss(pss).hogu(hogu)
                    .build());
                imported++;
            }
        }
        return Map.of("imported", imported);
    }

    @Transactional(readOnly = true)
    public String exportSchoolsCsv(UUID orgId, UUID tournamentId) {
        Set<UUID> coachOnlyIds = resolveCoachOnlyIds(orgId, tournamentId);
        List<TournamentModule> modules = moduleRepository.findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(tournamentId, orgId);
        Set<UUID> competitorPersonIds = new HashSet<>();
        for (TournamentModule m : modules) {
            for (ModuleCompetitor mc : moduleCompetitorRepository.findByModuleIdAndOrgIdAndIsActiveTrue(m.getId(), orgId)) {
                if (!coachOnlyIds.contains(mc.getPersonId())) {
                    competitorPersonIds.add(mc.getPersonId());
                }
            }
        }

        Map<UUID, School> schools = schoolRepository.findByOrgIdOrderByNameAsc(orgId).stream()
            .collect(Collectors.toMap(School::getId, Function.identity()));
        Map<String, Long> counts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (!competitorPersonIds.isEmpty()) {
            for (Person p : personRepository.findByIdInAndOrgId(new ArrayList<>(competitorPersonIds), orgId)) {
                School s = p.getSchoolId() != null ? schools.get(p.getSchoolId()) : null;
                String name = s != null ? (s.getDisplayName() != null ? s.getDisplayName() : s.getName()) : "Unattached";
                counts.merge(name, 1L, Long::sum);
            }
        }

        StringBuilder sb = new StringBuilder("School Name,Competitor Count\n");
        counts.forEach((name, count) -> sb.append('"').append(name.replace("\"", "\"\"")).append('"').append(',').append(count).append('\n'));
        return sb.toString();
    }

    @Transactional(readOnly = true)
    public String exportResultsCsv(UUID orgId, UUID tournamentId, boolean includeExhibition) {
        List<DivisionRun> brackets = divisionRunRepository
            .findByTournamentIdAndOrgIdAndIsActiveTrueOrderBySequenceOrderAsc(tournamentId, orgId)
            .stream()
            .filter(b -> includeExhibition || !b.isExhibition())
            .toList();
        if (brackets.isEmpty()) {
            return "Bracket Name,Exhibition,Athlete Name,Membership Id,Placement\n";
        }
        Map<UUID, DivisionRun> bracketMap = brackets.stream().collect(Collectors.toMap(DivisionRun::getId, Function.identity()));
        List<BracketResult> results = bracketResultRepository.findByDivisionRunIdInAndOrgIdOrderByPlacementAsc(
            brackets.stream().map(DivisionRun::getId).toList(), orgId);
        Map<UUID, Person> personMap = personRepository.findByOrgIdOrderByLastNameAscFirstNameAsc(orgId).stream()
            .collect(Collectors.toMap(Person::getId, Function.identity()));

        StringBuilder sb = new StringBuilder("Bracket Name,Exhibition,Athlete Name,Membership Id,Placement\n");
        for (BracketResult r : results) {
            DivisionRun b = bracketMap.get(r.getDivisionRunId());
            Person p = personMap.get(r.getPersonId());
            String bName = b != null ? (b.getDisplayName() != null ? b.getDisplayName() : b.getName()) : "";
            String pName = p != null ? p.getFirstName() + " " + p.getLastName() : "";
            String memId = p != null && p.getMembershipId() != null ? p.getMembershipId() : "";
            sb.append('"').append(bName.replace("\"", "\"\"")).append('"').append(',')
                .append(b != null && b.isExhibition()).append(',')
                .append('"').append(pName.replace("\"", "\"\"")).append('"').append(',')
                .append('"').append(memId.replace("\"", "\"\"")).append('"').append(',')
                .append(r.getPlacement()).append('\n');
        }
        return sb.toString();
    }

    private Set<UUID> resolveCoachOnlyIds(UUID orgId, UUID tournamentId) {
        Optional<TournamentRole> coachRole = roleRepository.findByOrgIdAndNameIgnoreCase(orgId, "COACH");
        if (coachRole.isEmpty()) return Set.of();
        UUID coachId = coachRole.get().getId();
        UUID athleteId = roleRepository.findByOrgIdAndNameIgnoreCase(orgId, "ATHLETE").map(TournamentRole::getId).orElse(null);

        List<PersonRole> roles = personRoleRepository.findByTournamentIdAndOrgIdAndIsActiveTrue(tournamentId, orgId);
        Set<UUID> coaches = roles.stream().filter(r -> coachId.equals(r.getRoleId())).map(PersonRole::getPersonId).collect(Collectors.toSet());
        if (athleteId != null) {
            roles.stream().filter(r -> athleteId.equals(r.getRoleId())).map(PersonRole::getPersonId).forEach(coaches::remove);
        }
        return coaches;
    }

    private static String[] parseCsvLine(String line) {
        return line.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", -1);
    }

    private static String col(String[] cols, int i) {
        if (i >= cols.length || cols[i] == null) return "";
        return cols[i].trim().replaceAll("^\"|\"$", "");
    }

    private static String nullIfBlank(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }

    private static LocalDate parseDate(String s) {
        return (s == null || s.isBlank()) ? null : LocalDate.parse(s);
    }

    private static Double parseDouble(String s) {
        return (s == null || s.isBlank()) ? null : Double.parseDouble(s);
    }

    private static Integer parseInt(String s) {
        return (s == null || s.isBlank()) ? null : Integer.parseInt(s);
    }

    private static BigDecimal parseDecimal(String s) {
        return (s == null || s.isBlank()) ? null : new BigDecimal(s);
    }
}
