package com.kahua.tournament.controller;

import com.kahua.tournament.dto.ScoreDtos.PublicMatchSummaryDto;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kahua.tournament.service.BracketService;
import com.kahua.tournament.service.DivisionAssignmentService;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.context.OrgContextHolder;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class BracketSlotSwapAndPrivacyControllerTest {

    @Autowired private TournamentRepository tournamentRepository;
    @Autowired private TournamentModuleRepository moduleRepository;
    @Autowired private DivisionRepository divisionRepository;
    @Autowired private ModuleCompetitorRepository moduleCompetitorRepository;
    @Autowired private PersonRepository personRepository;
    @Autowired private DivisionRunRepository divisionRunRepository;
    @Autowired private MatchOrHeatRepository matchOrHeatRepository;
    @Autowired private BracketService bracketService;
    @Autowired private DivisionAssignmentService divisionAssignmentService;
    @Autowired private BracketController bracketController;
    @Autowired private PublicTournamentController publicTournamentController;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void enforcesSwapGuardrailsAndSanitizesPublicBracketPii() {
        UUID orgId = UUID.randomUUID();
        var auth = new UsernamePasswordAuthenticationToken(
            UUID.randomUUID().toString(), "n/a",
            List.of(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("ORG_" + orgId))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
        OrgContextHolder.set(new OrgContext(
            UUID.randomUUID(), "admin", orgId, false, false,
            Set.of(PlatformRole.ORG_ADMIN),
            Map.of(SubApp.RINGSIDE, AccessTier.MANAGER),
            List.of()
        ));
        try {

        Tournament tournament = tournamentRepository.save(Tournament.builder()
            .orgId(orgId)
            .name("Privacy & Swap Cup")
            .settingsJson(objectMapper.createObjectNode())
            .build());
        TournamentModule module = moduleRepository.save(TournamentModule.builder()
            .orgId(orgId).tournamentId(tournament.getId()).name("Sparring").build());
        Division division = divisionRepository.save(Division.builder()
            .orgId(orgId).moduleId(module.getId()).name("Open").build());

        for (int i = 1; i <= 3; i++) {
            Person p = personRepository.save(Person.builder()
                .orgId(orgId)
                .firstName("Jordan" + i)
                .lastName("SecretLastName" + i)
                .email("secret" + i + "@example.com")
                .city("Honolulu")
                .state("HI")
                .build());
            moduleCompetitorRepository.save(ModuleCompetitor.builder()
                .orgId(orgId).moduleId(module.getId()).personId(p.getId()).build());
        }

        divisionAssignmentService.autoAssignTournament(orgId, tournament.getId(), false, null);
        DivisionRun run = bracketService.generateForDivision(orgId, division.getId(), false);
        assertThat(run).isNotNull();

        List<MatchOrHeat> r1 = matchOrHeatRepository
            .findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(run.getId())
            .stream().filter(m -> m.getRoundNumber() == 1).toList();
        assertThat(r1).hasSize(2);

        // Find which match has the BYE (null competitor2)
        MatchOrHeat byeMatch = r1.stream().filter(m -> m.getCompetitor2PersonId() == null).findFirst().orElseThrow();
        MatchOrHeat fullMatch = r1.stream().filter(m -> !m.getId().equals(byeMatch.getId())).findFirst().orElseThrow();

        // Swapping the single real competitor out of byeMatch with the BYE slot of byeMatch? No, swapping byeMatch side 1 (real) with byeMatch side 2 (BYE) keeps 1 real,
        // whereas swapping byeMatch side 1 (real) with another match's BYE or swapping fullMatch's competitor into byeMatch's BYE is valid,
        // while swapping byeMatch side 1 (real) with... wait: if we swap byeMatch side 2 (BYE) with fullMatch side 1 (real), fullMatch still has side 2 (real) and byeMatch gets 2 reals.
        // To test BYE vs BYE rejection: swap byeMatch side 1 (real) with byeMatch's own side 2? No, in 3-person bracket there is only 1 BYE!
        // With 5-person bracket (P=8, 3 BYEs), swapping the real competitor from BYE-match A into BYE-match B's BYE slot leaves BYE-match A with BYE vs BYE -> 400!
        // Let's verify valid swap first, then public privacy sanitization, then 409 on IN_PROGRESS:
        var swapResp = bracketController.swapRound1Slots(
            run.getId(),
            orgId.toString(),
            Map.of(
                "match1Id", fullMatch.getId().toString(), "side1", 1,
                "match2Id", byeMatch.getId().toString(), "side2", 1
            ),
            auth
        );
        assertThat(swapResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        // Public bracket masks names to "First L." and strips email/city/state/lastName
        @SuppressWarnings("unchecked")
        Map<String, Object> publicBody = publicTournamentController.getPublicBracket(tournament.getId(), run.getId()).getBody();
        assertThat(publicBody).isNotNull();
        @SuppressWarnings("unchecked")
        List<PublicMatchSummaryDto> publicMatches = (List<PublicMatchSummaryDto>) publicBody.get("matches");
        for (PublicMatchSummaryDto pm : publicMatches) {
            JsonNode pJson = pm.participantsJson();
            String jsonText = pJson.toString();
            assertThat(jsonText).doesNotContain("SecretLastName");
            assertThat(jsonText).doesNotContain("secret1@example.com");
            assertThat(jsonText).doesNotContain("Honolulu");
        }

        // Started bracket rejects swap with 409 CONFLICT
        run.setStatus("IN_PROGRESS");
        divisionRunRepository.save(run);
        assertThatThrownBy(() -> bracketController.swapRound1Slots(
            run.getId(),
            orgId.toString(),
            Map.of(
                "match1Id", fullMatch.getId().toString(), "side1", 1,
                "match2Id", byeMatch.getId().toString(), "side2", 1
            ),
            auth
        ))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(e -> ((ResponseStatusException) e).getStatusCode())
            .isEqualTo(HttpStatus.CONFLICT);
        } finally {
            OrgContextHolder.clear();
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void rejectsSwapThatWouldCreateByeVsByeWith400() {
        UUID orgId = UUID.randomUUID();
        var auth = new UsernamePasswordAuthenticationToken(
            UUID.randomUUID().toString(), "n/a",
            List.of(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("ORG_" + orgId))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
        OrgContextHolder.set(new OrgContext(
            UUID.randomUUID(), "admin", orgId, false, false,
            Set.of(PlatformRole.ORG_ADMIN),
            Map.of(SubApp.RINGSIDE, AccessTier.MANAGER),
            List.of()
        ));
        try {

        Tournament tournament = tournamentRepository.save(Tournament.builder()
            .orgId(orgId).name("Bye Guardrail Cup").settingsJson(objectMapper.createObjectNode()).build());
        TournamentModule module = moduleRepository.save(TournamentModule.builder()
            .orgId(orgId).tournamentId(tournament.getId()).name("Forms").build());
        Division division = divisionRepository.save(Division.builder()
            .orgId(orgId).moduleId(module.getId()).name("Open 5").build());

        for (int i = 1; i <= 5; i++) {
            Person p = personRepository.save(Person.builder()
                .orgId(orgId).firstName("P" + i).lastName("Last" + i).build());
            moduleCompetitorRepository.save(ModuleCompetitor.builder()
                .orgId(orgId).moduleId(module.getId()).personId(p.getId()).build());
        }

        divisionAssignmentService.autoAssignTournament(orgId, tournament.getId(), false, null);
        DivisionRun run = bracketService.generateForDivision(orgId, division.getId(), false);
        List<MatchOrHeat> byeMatches = matchOrHeatRepository
            .findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(run.getId())
            .stream()
            .filter(m -> m.getRoundNumber() == 1 && (m.getCompetitor1PersonId() == null || m.getCompetitor2PersonId() == null))
            .toList();
        assertThat(byeMatches.size()).isGreaterThanOrEqualTo(2);

        MatchOrHeat mA = byeMatches.get(0);
        MatchOrHeat mB = byeMatches.get(1);
        int realSideA = mA.getCompetitor1PersonId() != null ? 1 : 2;
        int byeSideB = mB.getCompetitor1PersonId() == null ? 1 : 2;

        assertThatThrownBy(() -> bracketController.swapRound1Slots(
            run.getId(),
            orgId.toString(),
            Map.of(
                "match1Id", mA.getId().toString(), "side1", realSideA,
                "match2Id", mB.getId().toString(), "side2", byeSideB
            ),
            auth
        ))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(e -> ((ResponseStatusException) e).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        } finally {
            OrgContextHolder.clear();
            SecurityContextHolder.clearContext();
        }
    }
}
