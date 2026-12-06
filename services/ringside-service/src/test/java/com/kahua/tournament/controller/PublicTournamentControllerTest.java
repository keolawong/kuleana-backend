package com.kahua.tournament.controller;

import com.kahua.tournament.dto.ScoreDtos.PublicTournamentOverviewDto;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class PublicTournamentControllerTest {

    @Autowired private PublicTournamentController controller;
    @Autowired private TournamentRepository tournamentRepository;
    @Autowired private EventConfigRepository eventConfigRepository;
    @Autowired private DivisionRunRepository divisionRunRepository;
    @Autowired private CompetitorEntryRepository competitorEntryRepository;
    @Autowired private MatchOrHeatRepository matchOrHeatRepository;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void publicOverviewOmitsUnfinalizedMatchesAndFullLegalNames() {
        UUID orgId = UUID.randomUUID();
        Tournament t = tournamentRepository.save(Tournament.builder()
            .orgId(orgId).name("Aloha Cup").settingsJson(objectMapper.createObjectNode()).build());
        EventConfig cfg = eventConfigRepository.save(EventConfig.builder()
            .orgId(orgId).code("KATA").name("Forms").scoringEngineType("PANEL_JUDGED")
            .scoreboardTemplate("FORMS_PANEL").rulesJson(objectMapper.createObjectNode()).build());
        DivisionRun div = divisionRunRepository.save(DivisionRun.builder()
            .orgId(orgId).tournamentId(t.getId()).eventConfigId(cfg.getId()).name("Youth 10-12").build());

        competitorEntryRepository.save(CompetitorEntry.builder()
            .orgId(orgId).divisionRunId(div.getId())
            .displayName("Jordan Kamehameha")
            .publicDisplayName("Jordan K.")
            .clubOrTeam("Honolulu Dojo")
            .build());

        matchOrHeatRepository.save(MatchOrHeat.builder()
            .orgId(orgId).divisionRunId(div.getId()).status("LIVE")
            .participantsJson(objectMapper.createObjectNode()).clockStateJson(objectMapper.createObjectNode()).build());
        matchOrHeatRepository.save(MatchOrHeat.builder()
            .orgId(orgId).divisionRunId(div.getId()).status("COMPLETED")
            .participantsJson(objectMapper.createObjectNode()).clockStateJson(objectMapper.createObjectNode()).build());

        PublicTournamentOverviewDto overview = controller.getOverview(t.getId()).getBody();
        assertThat(overview).isNotNull();
        assertThat(overview.divisions()).hasSize(1);
        assertThat(overview.divisions().getFirst().competitors().getFirst().publicDisplayName()).isEqualTo("Jordan K.");
        assertThat(overview.divisions().getFirst().finalizedMatches()).hasSize(1);

        var list = controller.listTournaments().getBody();
        assertThat(list).isNotNull();
        assertThat(list).anyMatch(item -> item.tournamentId().equals(t.getId()) && item.divisionCount() == 1);
    }
}
