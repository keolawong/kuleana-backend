package com.kahua.tournament.service;

import com.kahua.tournament.entity.Tournament;
import com.kahua.tournament.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class IntakeIntegrationServiceSyncTest {

    private TournamentRepository tournamentRepository;
    private TournamentModuleRepository moduleRepository;
    private IntakeIntegrationService service;
    private MockRestServiceServer server;
    private UUID orgId;
    private UUID tournamentId;
    private UUID formId;

    @BeforeEach
    void setUp() {
        tournamentRepository = mock(TournamentRepository.class);
        moduleRepository = mock(TournamentModuleRepository.class);
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();

        service = new IntakeIntegrationService(
            tournamentRepository,
            moduleRepository,
            mock(ModuleCompetitorRepository.class),
            mock(DivisionRepository.class),
            mock(DivisionRunRepository.class),
            mock(CompetitorEntryRepository.class),
            mock(PersonRepository.class),
            mock(SchoolRepository.class),
            mock(RankRepository.class),
            mock(RankGroupRankRepository.class),
            mock(TournamentCollectionItemRepository.class),
            mock(PendingRosterChangeRepository.class),
            mock(DivisionService.class),
            mock(DivisionAssignmentService.class),
            mock(DivisionAssignmentRepository.class),
            mock(BracketService.class),
            mock(TrackerEventClient.class),
            builder,
            new ObjectMapper()
        );
        ReflectionTestUtils.setField(service, "registrationBaseUrl", "http://intake.local");
        ReflectionTestUtils.setField(service, "internalApiKey", "test-key");

        orgId = UUID.randomUUID();
        tournamentId = UUID.randomUUID();
        formId = UUID.randomUUID();
        Tournament tournament = Tournament.builder()
            .id(tournamentId)
            .orgId(orgId)
            .name("Open")
            .sourceFormId(formId)
            .build();
        when(tournamentRepository.findByIdAndOrgId(tournamentId, orgId)).thenReturn(Optional.of(tournament));
        when(moduleRepository.findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(tournamentId, orgId))
            .thenReturn(List.of());
    }

    @Test
    void syncIntakeRegistrationsReturnsUnlinkedNoticeWhenNoFormOrOperationLinked() {
        UUID unlinkedId = UUID.randomUUID();
        Tournament unlinked = Tournament.builder()
            .id(unlinkedId)
            .orgId(orgId)
            .name("Manual Import Open")
            .build();
        when(tournamentRepository.findByIdAndOrgId(unlinkedId, orgId)).thenReturn(Optional.of(unlinked));
        when(moduleRepository.findByTournamentIdAndOrgIdAndIsActiveTrueOrderByNameAsc(unlinkedId, orgId))
            .thenReturn(List.of());

        Map<String, Object> result = service.syncIntakeRegistrations(orgId, unlinkedId);

        assertThat(result).containsEntry("linked", false)
            .containsEntry("formsScanned", 0)
            .containsEntry("submissionsScanned", 0)
            .containsEntry("syncedCount", 0);
        assertThat(String.valueOf(result.get("message"))).contains("not linked");
    }

    @Test
    void syncIntakeRegistrationsReturnsSummaryOnSuccess() {
        server.expect(requestTo("http://intake.local/api/internal/registration/replay-ringside-sync"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-Internal-Api-Key", "test-key"))
            .andExpect(header("X-Internal-Task-Key", "test-key"))
            .andRespond(withSuccess(
                "{\"formsScanned\":1,\"submissionsScanned\":4,\"syncedCount\":3,\"skippedCount\":1,\"failedCount\":0}",
                MediaType.APPLICATION_JSON));

        Map<String, Object> result = service.syncIntakeRegistrations(orgId, tournamentId);

        assertThat(result).containsEntry("linked", true)
            .containsEntry("formsScanned", 1)
            .containsEntry("submissionsScanned", 4)
            .containsEntry("syncedCount", 3)
            .containsEntry("skippedCount", 1)
            .containsEntry("failedCount", 0);
        server.verify();
    }

    @Test
    void syncIntakeRegistrationsTranslatesUpstream404To502() {
        server.expect(requestTo("http://intake.local/api/internal/registration/replay-ringside-sync"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withStatus(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"No static resource api/internal/registration/replay-ringside-sync\"}"));

        assertThatThrownBy(() -> service.syncIntakeRegistrations(orgId, tournamentId))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> {
                ResponseStatusException rse = (ResponseStatusException) ex;
                assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
                assertThat(rse.getReason()).contains("404").contains("intake-service");
            });
        server.verify();
    }

    @Test
    void syncIntakeRegistrationsTranslatesUpstream500To502() {
        server.expect(requestTo("http://intake.local/api/internal/registration/replay-ringside-sync"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"boom\"}"));

        assertThatThrownBy(() -> service.syncIntakeRegistrations(orgId, tournamentId))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> {
                ResponseStatusException rse = (ResponseStatusException) ex;
                assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
                assertThat(rse.getReason()).contains("HTTP 500");
            });
        server.verify();
    }
}
