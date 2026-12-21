package com.kahua.registration.service;

import com.kahua.registration.entity.*;
import com.kahua.registration.repository.RegistrationSubmissionRepository;
import com.kahua.registration.repository.RegistrationSubmissionSelectionRepository;
import com.kahua.registration.repository.SignedAgreementRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(MockitoExtension.class)
class RingsideTournamentSyncAdapterTest {

    @Mock private RegistrationSubmissionRepository submissionRepository;
    @Mock private RegistrationSubmissionSelectionRepository selectionRepository;
    @Mock private SignedAgreementRepository signedAgreementRepository;
    @Mock private EsignAgreementService esignAgreementService;

    private MockRestServiceServer mockServer;
    private RingsideTournamentSyncAdapter adapter;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();
        adapter = new RingsideTournamentSyncAdapter(
            submissionRepository,
            selectionRepository,
            signedAgreementRepository,
            esignAgreementService,
            builder
        );
        ReflectionTestUtils.setField(adapter, "ringsideBaseUrl", "http://ringside.local");
        ReflectionTestUtils.setField(adapter, "internalApiKey", "test-key");
    }

    @Test
    void skipsSubmissionWhenWaiverPending() {
        UUID subId = UUID.randomUUID();
        RegistrationForm form = RegistrationForm.builder()
            .id(UUID.randomUUID())
            .formMode(FormMode.COMPETITION_CATEGORIES)
            .build();
        RegistrationSubmission submission = RegistrationSubmission.builder()
            .id(subId)
            .orgId(UUID.randomUUID())
            .form(form)
            .status(SubmissionStatus.SUBMITTED)
            .build();

        when(submissionRepository.findById(subId)).thenReturn(Optional.of(submission));
        when(signedAgreementRepository.findBySubmissionId(subId)).thenReturn(List.of());
        when(esignAgreementService.computeWaiverSummary(any(), any()))
            .thenReturn(new EsignAgreementService.WaiverSummary("PENDING", "HARD_BLOCK"));

        adapter.syncSubmission(RegistrationOutbox.builder().submissionId(subId).eventType("SUBMISSION_CONFIRMED").build());
        mockServer.verify();
    }

    @Test
    void syncsSubmittedAndWaiverVerifiedSubmissionWithJobRefAndLocation() {
        UUID orgId = UUID.randomUUID();
        UUID formId = UUID.randomUUID();
        UUID tournId = UUID.randomUUID();
        UUID subId = UUID.randomUUID();
        String jobRef = UUID.randomUUID().toString();

        RegistrationForm form = RegistrationForm.builder()
            .id(formId)
            .orgId(orgId)
            .formMode(FormMode.COMPETITION_CATEGORIES)
            .tournamentId(tournId)
            .externalEventId(UUID.randomUUID().toString())
            .build();

        RegistrationSubmission submission = RegistrationSubmission.builder()
            .id(subId)
            .orgId(orgId)
            .form(form)
            .status(SubmissionStatus.SUBMITTED)
            .participantProfileJson(objectMapper.valueToTree(Map.of(
                "firstName", "Maya",
                "lastName", "Lin",
                "dateOfBirth", "2014-05-10",
                "gender", "Female"
            )))
            .answersJson(objectMapper.valueToTree(Map.of(
                "schoolName", "Pacific TKD",
                "city", "Honolulu",
                "state", "HI",
                "weight", 85.5
            )))
            .build();

        RegistrationJob job = RegistrationJob.builder()
            .id(UUID.randomUUID())
            .externalJobRef(jobRef)
            .title("Olympic Sparring")
            .build();
        RegistrationOption option = RegistrationOption.builder()
            .id(UUID.randomUUID())
            .job(job)
            .label("Division")
            .build();
        RegistrationSubmissionSelection sel = RegistrationSubmissionSelection.builder()
            .option(option)
            .status(SelectionStatus.ACTIVE)
            .build();

        when(submissionRepository.findById(subId)).thenReturn(Optional.of(submission));
        when(signedAgreementRepository.findBySubmissionId(subId)).thenReturn(List.of());
        when(esignAgreementService.computeWaiverSummary(any(), any()))
            .thenReturn(new EsignAgreementService.WaiverSummary("SIGNED", "HARD_BLOCK"));
        when(selectionRepository.findBySubmissionIdAndStatus(subId, SelectionStatus.ACTIVE))
            .thenReturn(List.of(sel));

        mockServer.expect(requestTo("http://ringside.local/api/internal/tournaments/intake-sync"))
            .andExpect(method(org.springframework.http.HttpMethod.POST))
            .andExpect(header("X-Internal-Task-Key", "test-key"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.tournamentId").value(tournId.toString()))
            .andExpect(jsonPath("$.schoolName").value("Pacific TKD"))
            .andExpect(jsonPath("$.city").value("Honolulu"))
            .andExpect(jsonPath("$.state").value("HI"))
            .andExpect(jsonPath("$.selections[0].externalJobRef").value(jobRef))
            .andExpect(jsonPath("$.selections[0].jobTitle").value("Olympic Sparring"))
            .andRespond(withSuccess());

        adapter.syncSubmission(RegistrationOutbox.builder().submissionId(subId).eventType("SUBMISSION_CONFIRMED").build());
        mockServer.verify();
    }
}
