package com.kahua.registration.service;

import com.kahua.registration.entity.*;
import com.kahua.registration.repository.RegistrationSubmissionRepository;
import com.kahua.registration.repository.RegistrationSubmissionSelectionRepository;
import com.kahua.registration.repository.SignedAgreementRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class RingsideTournamentSyncAdapter {

    private final RegistrationSubmissionRepository submissionRepository;
    private final RegistrationSubmissionSelectionRepository selectionRepository;
    private final SignedAgreementRepository signedAgreementRepository;
    private final EsignAgreementService esignAgreementService;
    private final RestClient.Builder restClientBuilder;

    @Value("${kahua.ringside.base-url:http://localhost:8085}")
    private String ringsideBaseUrl;

    @Value("${security.internal-task-api-key}")
    private String internalApiKey;

    public void syncSubmission(RegistrationOutbox outbox) {
        RegistrationSubmission submission = submissionRepository.findById(outbox.getSubmissionId())
                .orElseThrow(() -> new IllegalStateException("Submission not found for outbox: " + outbox.getSubmissionId()));
        syncSubmissionEntity(submission, outbox.getEventType());
    }

    public boolean syncSubmissionEntity(RegistrationSubmission submission, String eventType) {
        RegistrationForm form = submission.getForm();
        if (form == null) {
            return false;
        }
        FormMode formMode = form.getFormMode();
        boolean isTournamentLinked = formMode == FormMode.COMPETITION_CATEGORIES
                || formMode == FormMode.HYBRID
                || form.getTournamentId() != null;
        if (!isTournamentLinked) {
            return false;
        }

        boolean isCancelled = submission.getStatus() == SubmissionStatus.CANCELLED
                || submission.getCancelledAtUtc() != null;

        if (!isCancelled) {
            if (submission.getStatus() != SubmissionStatus.SUBMITTED) {
                log.info("Skipping ringside sync for submission {} (status={})",
                        submission.getId(), submission.getStatus());
                return false;
            }
            List<SignedAgreement> signedAgreements = signedAgreementRepository.findBySubmissionId(submission.getId());
            EsignAgreementService.WaiverSummary waiverSummary =
                    esignAgreementService.computeWaiverSummary(submission, signedAgreements);
            String waiverStatus = waiverSummary != null ? waiverSummary.waiverStatus() : "PENDING";
            if (!"SIGNED".equalsIgnoreCase(waiverStatus) && !"NOT_APPLICABLE".equalsIgnoreCase(waiverStatus)) {
                log.info("Skipping ringside sync for submission {} until waiver is verified (waiverStatus={})",
                        submission.getId(), waiverStatus);
                return false;
            }
        }

        JsonNode profile = submission.getParticipantProfileJson();
        JsonNode answers = submission.getAnswersJson();

        String firstName = firstNonBlank(textField(profile, "firstName"), textField(answers, "firstName"), "Competitor");
        String lastName = firstNonBlank(textField(profile, "lastName"), textField(answers, "lastName"), "");
        String email = firstNonBlank(textField(profile, "email"), textField(answers, "email"), null);
        String dob = firstNonBlank(textField(profile, "dateOfBirth"), textField(answers, "dateOfBirth"),
                textField(answers, "dob"), null);
        Double weight = firstNonNull(numberField(answers, "weight"), numberField(profile, "weight"));
        Double height = firstNonNull(numberField(answers, "height"), numberField(profile, "height"));
        String gender = firstNonBlank(textField(profile, "gender"), textField(answers, "gender"), null);
        String rankName = firstNonBlank(textField(answers, "rank"), textField(answers, "belt"),
                textField(answers, "skillTier"), null);
        String schoolName = firstNonBlank(
                textField(answers, "schoolName"),
                textField(answers, "school"),
                textField(answers, "club"),
                textField(answers, "dojo"),
                textField(answers, "team"),
                textField(profile, "schoolName"),
                textField(profile, "club"),
                null);
        String city = firstNonBlank(
                textField(answers, "city"),
                textField(answers, "schoolCity"),
                textField(profile, "city"),
                null);
        String state = firstNonBlank(
                textField(answers, "state"),
                textField(answers, "schoolState"),
                textField(profile, "state"),
                null);
        String membershipId = firstNonBlank(textField(answers, "membershipId"), textField(profile, "membershipId"), null);

        List<RegistrationSubmissionSelection> activeSelections = selectionRepository
                .findBySubmissionIdAndStatus(submission.getId(), SelectionStatus.ACTIVE);

        List<Map<String, Object>> selectionPayloads = new ArrayList<>();
        for (RegistrationSubmissionSelection sel : activeSelections) {
            RegistrationOption opt = sel.getOption();
            if (opt == null) {
                continue;
            }
            RegistrationJob job = opt.getJob();
            String externalJobRef = job != null && job.getExternalJobRef() != null && !job.getExternalJobRef().isBlank()
                    ? job.getExternalJobRef()
                    : (job != null && job.getId() != null ? job.getId().toString() : null);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("optionId", opt.getId());
            item.put("optionLabel", opt.getLabel());
            item.put("externalRefId", opt.getExternalRefId());
            item.put("externalJobRef", externalJobRef);
            item.put("jobTitle", job != null ? job.getTitle() : opt.getLabel());
            selectionPayloads.add(item);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orgId", submission.getOrgId());
        payload.put("formId", form.getId());
        payload.put("tournamentId", form.getTournamentId());
        payload.put("operationId", form.getExternalEventId());
        payload.put("submissionId", submission.getId());
        payload.put("eventType", isCancelled ? "SUBMISSION_CANCELLED" : (eventType != null ? eventType : "SUBMISSION_CONFIRMED"));
        payload.put("status", submission.getStatus().name());
        payload.put("waiverVerified", !isCancelled);
        payload.put("firstName", firstName);
        payload.put("lastName", lastName);
        payload.put("email", email);
        payload.put("dateOfBirth", dob);
        payload.put("gender", gender);
        payload.put("weight", weight);
        payload.put("height", height);
        payload.put("rankName", rankName);
        payload.put("schoolName", schoolName);
        payload.put("city", city);
        payload.put("state", state);
        payload.put("membershipId", membershipId);
        payload.put("customAttributes", answers);
        payload.put("selections", selectionPayloads);

        RestClient client = restClientBuilder.baseUrl(ringsideBaseUrl).build();
        client.post()
                .uri("/api/internal/tournaments/intake-sync")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Task-Key", internalApiKey)
                .header("X-Internal-Api-Key", internalApiKey)
                .body(payload)
                .retrieve()
                .toBodilessEntity();

        log.info("Synced submission {} ({} selections, cancelled={}) to ringside-service",
                submission.getId(), selectionPayloads.size(), isCancelled);
        return true;
    }

    private static String textField(JsonNode node, String key) {
        if (node != null && node.has(key) && !node.get(key).isNull()) {
            String val = node.get(key).asString("");
            if (!val.isBlank()) {
                return val.trim();
            }
        }
        return null;
    }

    private static Double numberField(JsonNode node, String key) {
        if (node != null && node.has(key) && !node.get(key).isNull()) {
            try {
                return Double.parseDouble(node.get(key).asString(""));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String firstNonBlank(String... values) {
        for (int i = 0; i < values.length - 1; i++) {
            if (values[i] != null && !values[i].isBlank()) {
                return values[i].trim();
            }
        }
        return values.length > 0 ? values[values.length - 1] : null;
    }

    private static Double firstNonNull(Double a, Double b) {
        return a != null ? a : b;
    }
}
