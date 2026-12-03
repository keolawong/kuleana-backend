package com.kahua.tournament.controller;

import com.kahua.tournament.dto.ScoreDtos.*;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class OperatorAndAdminControllerTest {

    @Autowired private AdminTournamentController adminController;
    @Autowired private OperatorRingController operatorController;
    @Autowired private InternalTournamentController internalController;
    @Autowired private DivisionRunRepository divisionRunRepository;
    @Autowired private MatchOrHeatRepository matchOrHeatRepository;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void adminAndOperatorLifecycleLocksRulesAndHandlesConflicts() {
        UUID orgId = UUID.randomUUID();
        var auth = new UsernamePasswordAuthenticationToken(
            "director", "n/a",
            List.of(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("ORG_" + orgId))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {

        Tournament t = adminController.createTournament(orgId.toString(), Map.of("name", "Pacific Cup"), auth).getBody();
        assertThat(t).isNotNull();

        Ring ring = adminController.createRing(t.getId(), orgId.toString(), Map.of("name", "Ring 1", "displayOrder", 1), auth).getBody();
        EventConfig cfg = adminController.createEventConfig(t.getId(), orgId.toString(), Map.of(
            "code", "SPARRING",
            "name", "Point Sparring",
            "scoringEngineType", "SINGLE_ELIMINATION",
            "scoreboardTemplate", "SPARRING_MATCH",
            "rulesJson", Map.of("type", "SPARRING", "rounds", 2, "roundDurationSec", 120)
        ), auth).getBody();

        DivisionRun div = divisionRunRepository.save(DivisionRun.builder()
            .orgId(orgId).tournamentId(t.getId()).eventConfigId(cfg.getId()).name("Black Belt Men").build());

        adminController.assignDivisionToRing(t.getId(), div.getId(), orgId.toString(), Map.of("ringId", ring.getId().toString()), auth);
        DivisionRun started = operatorController.startDivisionOnRing(t.getId(), ring.getId(), div.getId(), orgId.toString(), auth).getBody();
        assertThat(started).isNotNull();
        assertThat(started.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(started.getRulesLockedAtUtc()).isNotNull();

        adminController.setBroadcastBanner(t.getId(), orgId.toString(), Map.of("message", "Lunch at 12:30 PM"), auth);

        MatchOrHeat match = matchOrHeatRepository.save(MatchOrHeat.builder()
            .orgId(orgId).divisionRunId(div.getId())
            .participantsJson(objectMapper.valueToTree(Map.of("red", Map.of("score", 0), "blue", Map.of("score", 0))))
            .clockStateJson(objectMapper.createObjectNode())
            .build());

        var conflictResp = operatorController.submitEvents(
            t.getId(), orgId.toString(),
            new BatchScoreEventRequest(List.of(new ScoreEventCommand(
                UUID.randomUUID(), ring.getId(), match.getId(), "SCORE_AWARDED",
                objectMapper.valueToTree(Map.of("side", "red", "delta", 1)), null, 999L
            ))),
            auth
        );
        assertThat(conflictResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        assertThatThrownBy(() -> internalController.ingestFromVenueHub(
            t.getId(), "bad-key", orgId,
            new BatchScoreEventRequest(List.of(new ScoreEventCommand(
                UUID.randomUUID(), ring.getId(), match.getId(), "SCORE_AWARDED",
                objectMapper.createObjectNode(), null, null
            )))
        )).isInstanceOf(ResponseStatusException.class);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
