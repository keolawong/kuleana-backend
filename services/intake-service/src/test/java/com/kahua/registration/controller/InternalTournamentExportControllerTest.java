package com.kahua.registration.controller;

import com.kahua.registration.entity.*;
import com.kahua.registration.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class InternalTournamentExportControllerTest {

    @Autowired private InternalTournamentExportController controller;
    @Autowired private RegistrationFormRepository formRepository;
    @Autowired private RegistrationFormVersionRepository versionRepository;
    @Autowired private RegistrationJobRepository jobRepository;
    @Autowired private RegistrationOptionRepository optionRepository;
    @Autowired private RegistrationSubmissionRepository submissionRepository;
    @Autowired private RegistrationSubmissionSelectionRepository selectionRepository;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void rejectsInvalidInternalApiKey() {
        assertThatThrownBy(() -> controller.exportRoster(UUID.randomUUID(), "wrong-key"))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(e -> ((ResponseStatusException) e).getStatusCode())
            .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void exportsConfirmedCompetitorsWithPublicDisplayName() {
        UUID orgId = UUID.randomUUID();
        RegistrationForm form = formRepository.save(RegistrationForm.builder()
            .orgId(orgId)
            .slug("spring-open-" + UUID.randomUUID())
            .title("Spring Open")
            .formMode(FormMode.COMPETITION_CATEGORIES)
            .build());

        RegistrationFormVersion version = versionRepository.save(RegistrationFormVersion.builder()
            .form(form)
            .version(1)
            .schemaJson(objectMapper.createObjectNode())
            .logicRulesJson(objectMapper.createArrayNode())
            .configJson(objectMapper.createObjectNode())
            .cutoffWindowsJson(objectMapper.createArrayNode())
            .build());

        RegistrationOption option = optionRepository.save(RegistrationOption.builder()
            .formVersion(version)
            .optionType("DIVISION")
            .label("Youth 10-12 Novice")
            .metadataJson(objectMapper.createObjectNode())
            .visibleToRolesJson(objectMapper.createArrayNode())
            .build());

        RegistrationSubmission submitted = submissionRepository.save(RegistrationSubmission.builder()
            .orgId(orgId)
            .form(form)
            .formVersion(version)
            .accountUserId("user-1")
            .participantKey("p-1")
            .participantProfileJson(objectMapper.valueToTree(Map.of("firstName", "Jordan", "lastName", "Kamehameha")))
            .answersJson(objectMapper.valueToTree(Map.of("dojo", "Honolulu Dojo")))
            .adminFieldsJson(objectMapper.createObjectNode())
            .feeSnapshotJson(objectMapper.createObjectNode())
            .activeRolesJson(objectMapper.createArrayNode())
            .status(SubmissionStatus.SUBMITTED)
            .build());

        selectionRepository.save(RegistrationSubmissionSelection.builder()
            .submission(submitted)
            .option(option)
            .status(SelectionStatus.ACTIVE)
            .build());

        var response = controller.exportRoster(form.getId(), "test-internal-key").getBody();
        assertThat(response).isNotNull();
        assertThat(response.divisions()).hasSize(1);
        assertThat(response.divisions().getFirst().competitors()).hasSize(1);
        var comp = response.divisions().getFirst().competitors().getFirst();
        assertThat(comp.displayName()).isEqualTo("Jordan Kamehameha");
        assertThat(comp.publicDisplayName()).isEqualTo("Jordan K.");
        assertThat(comp.clubOrTeam()).isEqualTo("Honolulu Dojo");
    }

    @Test
    void exportsOperationAndFormEventsWithStableJobRef() {
        UUID orgId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        String jobRef = UUID.randomUUID().toString();

        RegistrationForm form = formRepository.save(RegistrationForm.builder()
            .orgId(orgId)
            .slug("op-events-" + UUID.randomUUID())
            .title("Regional Open")
            .formMode(FormMode.COMPETITION_CATEGORIES)
            .externalEventId(opId.toString())
            .build());

        RegistrationFormVersion version = versionRepository.save(RegistrationFormVersion.builder()
            .form(form)
            .version(1)
            .schemaJson(objectMapper.createObjectNode())
            .logicRulesJson(objectMapper.createArrayNode())
            .configJson(objectMapper.createObjectNode())
            .cutoffWindowsJson(objectMapper.createArrayNode())
            .build());

        RegistrationJob job = jobRepository.save(RegistrationJob.builder()
            .formVersion(version)
            .title("Pickleball Doubles")
            .externalJobRef(jobRef)
            .sortOrder(0)
            .build());

        optionRepository.save(RegistrationOption.builder()
            .formVersion(version)
            .job(job)
            .optionType("DIVISION")
            .label("Register")
            .metadataJson(objectMapper.createObjectNode())
            .visibleToRolesJson(objectMapper.createArrayNode())
            .build());

        var opEvents = controller.exportOperationEvents(opId.toString(), orgId, "test-internal-key", null).getBody();
        assertThat(opEvents).isNotNull();
        assertThat(opEvents.events()).hasSize(1);
        assertThat(opEvents.events().getFirst().externalJobRef()).isEqualTo(jobRef);
        assertThat(opEvents.events().getFirst().title()).isEqualTo("Pickleball Doubles");

        var formEvents = controller.exportFormEvents(form.getId(), "test-internal-key", null).getBody();
        assertThat(formEvents).isNotNull();
        assertThat(formEvents.events()).hasSize(1);
        assertThat(formEvents.events().getFirst().options()).hasSize(1);
    }
}
