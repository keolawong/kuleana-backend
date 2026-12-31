package com.kahua.registration.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.kahua.registration.dto.*;
import com.kahua.registration.entity.*;
import com.kahua.registration.repository.*;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;

@Service
@RequiredArgsConstructor
public class RegistrationSubmissionService {

    private static final Set<String> FORBIDDEN_PUBLIC_FIELDS = Set.of(
            "adminFields", "adminFieldsJson", "paymentStatus", "status", "syncStatus", "confirmationCode"
    );
    private static final Set<String> CHOICE_FIELD_TYPES = Set.of("select", "multi-select", "radio", "checkbox");
    private static final List<SubmissionStatus> QUOTA_COUNTED_STATUSES =
            List.of(SubmissionStatus.SUBMITTED, SubmissionStatus.WAITLISTED);
    private static final String CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RegistrationFormRepository formRepository;
    private final RegistrationFormVersionRepository versionRepository;
    private final RegistrationOptionRepository optionRepository;
    private final FormAccountQuotaRepository quotaRepository;
    private final RegistrationSubmissionRepository submissionRepository;
    private final RegistrationSubmissionSelectionRepository selectionRepository;
    private final SignedAgreementRepository signedAgreementRepository;
    private final RegistrationAuditLogRepository auditLogRepository;
    private final RegistrationOutboxRepository outboxRepository;
    private final RegistrationMerchandiseRepository merchandiseRepository;
    private final RegistrationSubmissionMerchandiseRepository submissionMerchandiseRepository;
    private final ConditionalLogicEvaluator conditionalLogicEvaluator;
    private final CutoffWindowEvaluator cutoffWindowEvaluator;
    private final EsignAgreementService esignAgreementService;
    private final RegistrationRoleService registrationRoleService;
    private final PayStructurePricingService payStructurePricingService;
    private final CloudTasksService cloudTasksService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    private final IntakeTrackingService trackingService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Transactional(readOnly = true)
    public PricingBreakdownDto quotePricing(String slug, String currentUserId, PricingQuoteRequestDto req) {
        RegistrationForm form = formRepository.findBySlugAndIsActiveTrue(slug)
                .orElseThrow(() -> new EntityNotFoundException("Registration form not found: " + slug));
        RegistrationFormVersion version = versionRepository.findTopByFormIdAndVersionGreaterThanOrderByVersionDesc(form.getId(), 0)
                .orElseThrow(() -> new EntityNotFoundException("No published version for form: " + slug));
        return payStructurePricingService.calculateQuote(
                version,
                req.getSelectedOptionIds(),
                req.getMerchandiseItems(),
                currentUserId,
                req.getParticipantEmail());
    }

    @Transactional
    public PublicSubmissionResponseDto saveDraft(String slug, String currentUserId, SubmissionDraftRequestDto req) {
        rejectProtectedFields(req.getUnknownFields());

        RegistrationForm form = formRepository.findBySlugAndIsActiveTrue(slug)
                .orElseThrow(() -> new EntityNotFoundException("Registration form not found: " + slug));
        RegistrationFormVersion version = versionRepository.findTopByFormIdAndVersionGreaterThanOrderByVersionDesc(form.getId(), 0)
                .orElseThrow(() -> new EntityNotFoundException("No published version for form: " + slug));

        CutoffWindowResultDto activeWindow = cutoffWindowEvaluator.verifyWindowForAction(
                form, version.getCutoffWindowsJson(), req.getExpectedWindowId(), "REGISTER");

        RegistrationRoleService.ResolvedRolesResult resolved =
                registrationRoleService.resolveActiveRoles(form, currentUserId, req.getLinkCode());

        ConvergedEvaluationResult conv = evaluateWithRoleConvergence(
                form,
                version,
                req.getParticipantProfile(),
                req.getAnswers(),
                resolved.activeRoles(),
                false);

        String participantKey = resolveParticipantKey(req.getParticipantKey(), currentUserId, req.getParticipantProfile());
        PricingBreakdownDto breakdown = payStructurePricingService.calculateQuote(
                version,
                req.getSelectedOptionIds(),
                req.getMerchandiseItems(),
                currentUserId,
                extractEmail(req.getParticipantProfile()));

        RegistrationSubmission submission = RegistrationSubmission.builder()
                .orgId(form.getOrgId())
                .form(form)
                .formVersion(version)
                .accountUserId(currentUserId)
                .participantKey(participantKey)
                .participantProfileJson(req.getParticipantProfile() != null ? req.getParticipantProfile() : objectMapper.createObjectNode())
                .answersJson(conv.eval().sanitizedAnswers())
                .adminFieldsJson(objectMapper.createObjectNode())
                .appliedWindowId(activeWindow != null ? activeWindow.getWindowId() : null)
                .feeSnapshotJson(activeWindow != null && activeWindow.getFeeTier() != null
                        ? activeWindow.getFeeTier() : objectMapper.createObjectNode())
                .totalFeeCents(breakdown.getGrandTotalCents())
                .pricingBreakdownJson(objectMapper.valueToTree(breakdown))
                .activeRolesJson(objectMapper.valueToTree(conv.finalActiveRoles()))
                .appliedLinkCode(resolved.appliedLinkCode())
                .paymentStatus(breakdown.getGrandTotalCents() > 0 ? PaymentStatus.PENDING : PaymentStatus.NOT_REQUIRED)
                .syncStatus(SyncStatus.PENDING)
                .status(SubmissionStatus.DRAFT)
                .build();

        RegistrationSubmission saved = submissionRepository.save(submission);
        persistSubmissionMerchandise(saved, breakdown);
        trackingService.recordServerEvent(
                saved.getOrgId(), saved.getForm().getId(), saved.getFormVersion().getId(), saved.getId(),
                TrackingCategory.SUBMISSION_LIFECYCLE, "draft.saved",
                "SUBMISSION", saved.getId().toString(), currentUserId, "REGISTRANT",
                null, null, null);
        return toPublicDto(saved);
    }

    @Transactional
    public PublicSubmissionResponseDto submitNew(
            String slug,
            String currentUserId,
            SubmissionSubmitRequestDto req,
            String ipAddress,
            String userAgent) {

        rejectProtectedFields(req.getUnknownFields());

        RegistrationForm form = formRepository.findBySlugAndIsActiveTrue(slug)
                .orElseThrow(() -> new EntityNotFoundException("Registration form not found: " + slug));

        RegistrationFormVersion version = req.getFormVersionId() != null
                ? versionRepository.findById(req.getFormVersionId())
                    .orElseThrow(() -> new EntityNotFoundException("Form version not found: " + req.getFormVersionId()))
                : versionRepository.findTopByFormIdAndVersionGreaterThanOrderByVersionDesc(form.getId(), 0)
                    .orElseThrow(() -> new EntityNotFoundException("No published version for form: " + slug));

        if (!version.getForm().getId().equals(form.getId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Form version does not belong to form: " + slug);
        }

        RegistrationSubmission draft = RegistrationSubmission.builder()
                .orgId(form.getOrgId())
                .form(form)
                .formVersion(version)
                .accountUserId(currentUserId)
                .participantKey(resolveParticipantKey(req.getParticipantKey(), currentUserId, req.getParticipantProfile()))
                .participantProfileJson(req.getParticipantProfile() != null ? req.getParticipantProfile() : objectMapper.createObjectNode())
                .answersJson(objectMapper.createObjectNode())
                .adminFieldsJson(objectMapper.createObjectNode())
                .feeSnapshotJson(objectMapper.createObjectNode())
                .paymentStatus(PaymentStatus.NOT_REQUIRED)
                .syncStatus(SyncStatus.PENDING)
                .status(SubmissionStatus.DRAFT)
                .build();

        draft = submissionRepository.save(draft);
        return finalizeSubmission(draft, req, ipAddress, userAgent);
    }

    @Transactional
    public PublicSubmissionResponseDto submitExistingDraft(
            UUID submissionId,
            String currentUserId,
            SubmissionSubmitRequestDto req,
            String ipAddress,
            String userAgent) {

        rejectProtectedFields(req.getUnknownFields());

        RegistrationSubmission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new EntityNotFoundException("Submission not found: " + submissionId));
        enforceOwnership(submission, currentUserId);

        if (submission.getStatus() != SubmissionStatus.DRAFT) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only DRAFT submissions can be submitted");
        }
        if (req.getParticipantProfile() != null) {
            submission.setParticipantProfileJson(req.getParticipantProfile());
        }
        if (req.getParticipantKey() != null && !req.getParticipantKey().isBlank()) {
            submission.setParticipantKey(req.getParticipantKey().trim());
        }

        return finalizeSubmission(submission, req, ipAddress, userAgent);
    }

    private PublicSubmissionResponseDto finalizeSubmission(
            RegistrationSubmission submission,
            SubmissionSubmitRequestDto req,
            String ipAddress,
            String userAgent) {

        RegistrationForm form = submission.getForm();
        RegistrationFormVersion version = submission.getFormVersion();

        CutoffWindowResultDto activeWindow = cutoffWindowEvaluator.verifyWindowForAction(
                form, version.getCutoffWindowsJson(), req.getExpectedWindowId(), "REGISTER");

        enforceQuotasWithLock(form, version, submission.getAccountUserId(), submission.getParticipantKey());

        String effectiveLinkCode = req.getLinkCode() != null ? req.getLinkCode() : submission.getAppliedLinkCode();
        RegistrationRoleService.ResolvedRolesResult resolved =
                registrationRoleService.resolveActiveRoles(form, submission.getAccountUserId(), effectiveLinkCode);

        ConvergedEvaluationResult conv = evaluateWithRoleConvergence(
                form,
                version,
                submission.getParticipantProfileJson(),
                req.getAnswers() != null ? req.getAnswers() : submission.getAnswersJson(),
                resolved.activeRoles(),
                true);

        registrationRoleService.syncQuestionAssignedRoles(
                form, submission.getAccountUserId(), conv.earnedQuestionRoles());

        List<String> finalActiveRoles = conv.finalActiveRoles();

        submission.setAnswersJson(conv.eval().sanitizedAnswers());
        submission.setAppliedWindowId(activeWindow != null ? activeWindow.getWindowId() : null);
        submission.setFeeSnapshotJson(activeWindow != null && activeWindow.getFeeTier() != null
                ? activeWindow.getFeeTier() : objectMapper.createObjectNode());
        submission.setActiveRolesJson(objectMapper.valueToTree(finalActiveRoles));
        submission.setAppliedLinkCode(resolved.appliedLinkCode());

        // Reserve capacity atomically
        List<UUID> optionIds = req.getSelectedOptionIds() != null ? req.getSelectedOptionIds() : List.of();
        List<RegistrationOption> selectedOptions = new ArrayList<>();
        boolean anyWaitlisted = false;
        Set<String> allowedOptionIds = activeWindow != null && activeWindow.getAvailableOptionIds() != null
                ? Set.copyOf(activeWindow.getAvailableOptionIds())
                : null;

        for (UUID optionId : optionIds) {
            RegistrationOption option = optionRepository.findById(optionId)
                    .orElseThrow(() -> new EntityNotFoundException("Registration option not found: " + optionId));
            if (!option.getFormVersion().getId().equals(version.getId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Option does not belong to active form version");
            }
            if (!registrationRoleService.isOptionVisibleToRoles(option, finalActiveRoles)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Option is not available for your registration role: " + option.getLabel());
            }
            validateJobAgeLimits(option, conv.eval().sanitizedAnswers(), submission.getParticipantProfileJson(), version, form);
            if (allowedOptionIds != null
                    && !allowedOptionIds.contains(option.getId().toString())
                    && (option.getExternalRefId() == null || !allowedOptionIds.contains(option.getExternalRefId()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Option is not available in the current registration window: " + option.getLabel());
            }

            int reserved = optionRepository.reserveCapacity(optionId);
            SelectionStatus selStatus;
            if (reserved > 0) {
                selStatus = SelectionStatus.ACTIVE;
            } else if (Boolean.TRUE.equals(req.getWaitlistOnFull())) {
                selStatus = SelectionStatus.WAITLISTED;
                anyWaitlisted = true;
            } else {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Option is full: " + option.getLabel());
            }

            selectedOptions.add(option);
            selectionRepository.save(RegistrationSubmissionSelection.builder()
                    .submission(submission)
                    .option(option)
                    .status(selStatus)
                    .build());
        }

        // Calculate pricing & persist merchandise
        PricingBreakdownDto breakdown = payStructurePricingService.calculateQuoteForOptions(
                version,
                selectedOptions,
                req.getMerchandiseItems(),
                submission.getAccountUserId(),
                extractEmail(submission.getParticipantProfileJson()),
                submission.getId());
        submission.setTotalFeeCents(breakdown.getGrandTotalCents());
        submission.setPricingBreakdownJson(objectMapper.valueToTree(breakdown));
        submission.setPaymentStatus(breakdown.getGrandTotalCents() > 0 ? PaymentStatus.PENDING : PaymentStatus.NOT_REQUIRED);
        persistSubmissionMerchandise(submission, breakdown);

        // Verify & persist ESIGN agreements
        esignAgreementService.verifyAndPersistSignatures(
                submission,
                version.getConfigJson(),
                form.getEventTimezone(),
                submission.getParticipantProfileJson(),
                conv.finalActiveRoles(),
                req.getSignedAgreements(),
                ipAddress,
                userAgent);

        OffsetDateTime now = OffsetDateTime.now(clock);
        submission.setStatus(anyWaitlisted && optionIds.size() == 1 ? SubmissionStatus.WAITLISTED : SubmissionStatus.SUBMITTED);
        submission.setSubmittedAtUtc(now);
        if (submission.getConfirmationCode() == null) {
            submission.setConfirmationCode(generateConfirmationCode());
        }
        RegistrationSubmission saved = submissionRepository.save(submission);

        writeAuditLog(saved.getOrgId(), saved.getId(), saved.getAccountUserId(), "SUBMIT", null, objectMapper.valueToTree(toPublicDto(saved)));
        enqueueOutbox(saved, "SUBMISSION_CONFIRMED");
        String esignSha256 = computeEsignSha256(saved.getId());
        Map<String, Object> submitMeta = new LinkedHashMap<>();
        submitMeta.put("formVersionId", saved.getFormVersion().getId().toString());
        if (esignSha256 != null) {
            submitMeta.put("esignSha256", esignSha256);
        }
        trackingService.recordServerEvent(
                saved.getOrgId(), saved.getForm().getId(), saved.getFormVersion().getId(), saved.getId(),
                TrackingCategory.SUBMISSION_LIFECYCLE, "submission.submitted",
                "SUBMISSION", saved.getId().toString(), saved.getAccountUserId(), "REGISTRANT",
                null, null, objectMapper.valueToTree(submitMeta));

        return toPublicDto(saved);
    }

    @Transactional
    public PublicSubmissionResponseDto updateSubmission(
            UUID submissionId,
            String currentUserId,
            SubmissionDraftRequestDto req) {
        return updateSubmission(submissionId, currentUserId, req, null, null);
    }

    @Transactional
    public PublicSubmissionResponseDto updateSubmission(
            UUID submissionId,
            String currentUserId,
            SubmissionDraftRequestDto req,
            String ipAddress,
            String userAgent) {

        rejectProtectedFields(req.getUnknownFields());

        RegistrationSubmission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new EntityNotFoundException("Submission not found: " + submissionId));
        enforceOwnership(submission, currentUserId);

        if (submission.getStatus() == SubmissionStatus.CANCELLED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cancelled submissions cannot be edited");
        }

        RegistrationForm form = submission.getForm();
        RegistrationFormVersion version = submission.getFormVersion();

        if (submission.getStatus() != SubmissionStatus.DRAFT) {
            cutoffWindowEvaluator.verifyWindowForAction(form, version.getCutoffWindowsJson(), req.getExpectedWindowId(), "EDIT");
        }

        JsonNode before = objectMapper.valueToTree(toPublicDto(submission));
        if (req.getParticipantProfile() != null) {
            submission.setParticipantProfileJson(req.getParticipantProfile());
        }

        String effectiveLinkCode = req.getLinkCode() != null ? req.getLinkCode() : submission.getAppliedLinkCode();
        RegistrationRoleService.ResolvedRolesResult resolved =
                registrationRoleService.resolveActiveRoles(form, currentUserId, effectiveLinkCode);

        boolean enforceRequired = submission.getStatus() != SubmissionStatus.DRAFT;
        ConvergedEvaluationResult conv = evaluateWithRoleConvergence(
                form,
                version,
                submission.getParticipantProfileJson(),
                req.getAnswers() != null ? req.getAnswers() : submission.getAnswersJson(),
                resolved.activeRoles(),
                enforceRequired);

        registrationRoleService.syncQuestionAssignedRoles(form, currentUserId, conv.earnedQuestionRoles());

        submission.setAnswersJson(conv.eval().sanitizedAnswers());
        submission.setActiveRolesJson(objectMapper.valueToTree(conv.finalActiveRoles()));
        submission.setAppliedLinkCode(resolved.appliedLinkCode());
        RegistrationSubmission saved = submissionRepository.save(submission);

        if (req.getSignedAgreements() != null && !req.getSignedAgreements().isEmpty()) {
            esignAgreementService.persistAdditionalSignatures(
                    saved,
                    version.getConfigJson(),
                    form.getEventTimezone(),
                    saved.getParticipantProfileJson(),
                    req.getSignedAgreements(),
                    ipAddress,
                    userAgent);
        }

        if (saved.getStatus() != SubmissionStatus.DRAFT) {
            writeAuditLog(saved.getOrgId(), saved.getId(), currentUserId, "UPDATE", before, objectMapper.valueToTree(toPublicDto(saved)));
            enqueueOutbox(saved, "SUBMISSION_UPDATED");
            List<String> changedFields = new ArrayList<>();
            if (req.getParticipantProfile() != null) {
                changedFields.add("participantProfile");
            }
            if (req.getAnswers() != null && req.getAnswers().isObject()) {
                req.getAnswers().propertyNames().stream()
                        .filter(k -> k != null && !TrackerEventClient.isPiiKey(k))
                        .forEach(changedFields::add);
            }
            if (req.getSignedAgreements() != null && !req.getSignedAgreements().isEmpty()) {
                changedFields.add("signedAgreements");
            }
            Map<String, Object> editDiff = new LinkedHashMap<>();
            editDiff.put("changedFields", changedFields);
            trackingService.recordServerEvent(
                    saved.getOrgId(), saved.getForm().getId(), saved.getFormVersion().getId(), saved.getId(),
                    TrackingCategory.SUBMISSION_LIFECYCLE, "registration.edited",
                    "SUBMISSION", saved.getId().toString(), currentUserId, "REGISTRANT",
                    null, objectMapper.valueToTree(editDiff), null);
        }

        return toPublicDto(saved);
    }

    @Transactional
    public PublicSubmissionResponseDto swapOption(
            UUID submissionId,
            String currentUserId,
            OptionSwapRequestDto req) {

        RegistrationSubmission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new EntityNotFoundException("Submission not found: " + submissionId));
        enforceOwnership(submission, currentUserId);

        if (submission.getStatus() != SubmissionStatus.SUBMITTED && submission.getStatus() != SubmissionStatus.WAITLISTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only active submissions can swap options");
        }

        RegistrationForm form = submission.getForm();
        RegistrationFormVersion version = submission.getFormVersion();
        cutoffWindowEvaluator.verifyWindowForAction(form, version.getCutoffWindowsJson(), req.getExpectedWindowId(), "SWAP");

        RegistrationSubmissionSelection oldSelection = selectionRepository
                .findBySubmissionIdAndOptionIdAndStatus(submissionId, req.getOldOptionId(), SelectionStatus.ACTIVE)
                .orElseThrow(() -> new EntityNotFoundException("Active selection not found for option: " + req.getOldOptionId()));

        RegistrationOption newOption = optionRepository.findById(req.getNewOptionId())
                .orElseThrow(() -> new EntityNotFoundException("New option not found: " + req.getNewOptionId()));
        if (!newOption.getFormVersion().getId().equals(version.getId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "New option does not belong to form version");
        }
        RegistrationRoleService.ResolvedRolesResult resolved =
                registrationRoleService.resolveActiveRoles(form, currentUserId, submission.getAppliedLinkCode());
        ConvergedEvaluationResult conv = evaluateWithRoleConvergence(
                form,
                version,
                submission.getParticipantProfileJson(),
                submission.getAnswersJson(),
                resolved.activeRoles(),
                false);
        if (!registrationRoleService.isOptionVisibleToRoles(newOption, conv.finalActiveRoles())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "New option is not available for your registration role: " + newOption.getLabel());
        }
        validateJobAgeLimits(newOption, submission.getAnswersJson(), submission.getParticipantProfileJson(), version, form);

        int reserved = optionRepository.reserveCapacity(newOption.getId());
        if (reserved == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "New option is at full capacity: " + newOption.getLabel());
        }

        oldSelection.setStatus(SelectionStatus.CANCELLED);
        selectionRepository.save(oldSelection);
        optionRepository.releaseCapacity(req.getOldOptionId());

        selectionRepository.save(RegistrationSubmissionSelection.builder()
                .submission(submission)
                .option(newOption)
                .status(SelectionStatus.ACTIVE)
                .build());

        writeAuditLog(submission.getOrgId(), submission.getId(), currentUserId, "SWAP_OPTION", null,
                objectMapper.valueToTree(Map.of("oldOptionId", req.getOldOptionId(), "newOptionId", req.getNewOptionId())));
        enqueueOutbox(submission, "SUBMISSION_SWAPPED");
        trackingService.recordServerEvent(
                submission.getOrgId(), submission.getForm().getId(), submission.getFormVersion().getId(), submission.getId(),
                TrackingCategory.SUBMISSION_LIFECYCLE, "registration.swapped",
                "SUBMISSION", submission.getId().toString(), currentUserId, "REGISTRANT",
                null,
                objectMapper.valueToTree(Map.of("oldOptionId", req.getOldOptionId().toString(), "newOptionId", req.getNewOptionId().toString())),
                null);

        return toPublicDto(submission);
    }

    @Transactional
    public PublicSubmissionResponseDto cancelSubmission(UUID submissionId, String currentUserId) {
        RegistrationSubmission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new EntityNotFoundException("Submission not found: " + submissionId));
        enforceOwnership(submission, currentUserId);

        if (submission.getStatus() == SubmissionStatus.CANCELLED) {
            return toPublicDto(submission);
        }

        RegistrationForm form = submission.getForm();
        RegistrationFormVersion version = submission.getFormVersion();
        if (submission.getStatus() != SubmissionStatus.DRAFT) {
            cutoffWindowEvaluator.verifyWindowForAction(form, version.getCutoffWindowsJson(), null, "CANCEL");
        }

        List<RegistrationSubmissionSelection> activeSelections = selectionRepository
                .findBySubmissionIdAndStatus(submissionId, SelectionStatus.ACTIVE);
        CancellationRepriceResultDto repriceResult = null;
        if (submission.getStatus() != SubmissionStatus.DRAFT && !activeSelections.isEmpty()) {
            List<UUID> cancelledOptIds = activeSelections.stream()
                    .map(s -> s.getOption().getId())
                    .toList();
            repriceResult = payStructurePricingService.computeCancellationReprice(submission, cancelledOptIds);
        }
        for (RegistrationSubmissionSelection sel : activeSelections) {
            sel.setStatus(SelectionStatus.CANCELLED);
            selectionRepository.save(sel);
            optionRepository.releaseCapacity(sel.getOption().getId());
        }

        submission.setStatus(SubmissionStatus.CANCELLED);
        submission.setCancelledAtUtc(OffsetDateTime.now(clock));
        RegistrationSubmission saved = submissionRepository.save(submission);

        writeAuditLog(saved.getOrgId(), saved.getId(), currentUserId, "CANCEL", null,
                repriceResult != null ? objectMapper.valueToTree(repriceResult) : null);
        enqueueOutbox(saved, "SUBMISSION_CANCELLED");
        trackingService.recordServerEvent(
                saved.getOrgId(), saved.getForm().getId(), saved.getFormVersion().getId(), saved.getId(),
                TrackingCategory.SUBMISSION_LIFECYCLE, "registration.cancel_confirmed",
                "SUBMISSION", saved.getId().toString(), currentUserId, "REGISTRANT",
                null, null, null);

        return toPublicDto(saved);
    }

    @Transactional(readOnly = true)
    public List<PublicSubmissionResponseDto> getMySubmissions(String currentUserId) {
        return submissionRepository.findByAccountUserIdOrderByCreatedAtUtcDesc(currentUserId).stream()
                .map(this::toPublicDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public PublicSubmissionResponseDto getMySubmission(UUID submissionId, String currentUserId) {
        RegistrationSubmission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new EntityNotFoundException("Submission not found: " + submissionId));
        enforceOwnership(submission, currentUserId);
        return toPublicDto(submission);
    }

    @Transactional(readOnly = true)
    public List<AdminSubmissionResponseDto> listAdminSubmissions(UUID orgId, UUID formId) {
        List<RegistrationSubmission> list = formId != null
                ? submissionRepository.findByOrgIdAndFormIdOrderByCreatedAtUtcDesc(orgId, formId)
                : submissionRepository.findByOrgIdOrderByCreatedAtUtcDesc(orgId);
        return list.stream().map(this::toAdminDto).toList();
    }

    @Transactional(readOnly = true)
    public AdminSubmissionResponseDto getAdminSubmission(UUID orgId, UUID submissionId) {
        RegistrationSubmission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new EntityNotFoundException("Submission not found: " + submissionId));
        if (!submission.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Submission belongs to another organization");
        }
        return toAdminDto(submission);
    }

    @Transactional
    public AdminSubmissionResponseDto patchAdminSubmission(
            UUID orgId,
            UUID submissionId,
            String adminUserId,
            AdminSubmissionPatchRequestDto req) {

        RegistrationSubmission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new EntityNotFoundException("Submission not found: " + submissionId));
        if (!submission.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Submission belongs to another organization");
        }

        JsonNode before = objectMapper.valueToTree(toAdminDto(submission));
        SubmissionStatus previousStatus = submission.getStatus();
        PaymentStatus previousPaymentStatus = submission.getPaymentStatus();
        boolean adminFieldsChanged = false;
        boolean statusChanged = false;
        boolean paymentStatusChanged = false;
        if (req.getAdminFieldsJson() != null) {
            submission.setAdminFieldsJson(req.getAdminFieldsJson());
            adminFieldsChanged = true;
        }
        if (req.getPaymentStatus() != null && req.getPaymentStatus() != previousPaymentStatus) {
            submission.setPaymentStatus(req.getPaymentStatus());
            paymentStatusChanged = true;
        }
        if (req.getStatus() != null && req.getStatus() != previousStatus) {
            submission.setStatus(req.getStatus());
            statusChanged = true;
        }
        RegistrationSubmission saved = submissionRepository.save(submission);
        JsonNode after = objectMapper.valueToTree(toAdminDto(saved));
        writeAuditLog(orgId, saved.getId(), adminUserId, "ADMIN_PATCH", before, after);
        if (statusChanged || paymentStatusChanged || adminFieldsChanged) {
            Map<String, Object> beforeDiff = new LinkedHashMap<>();
            Map<String, Object> afterDiff = new LinkedHashMap<>();
            if (statusChanged) {
                beforeDiff.put("status", previousStatus != null ? previousStatus.name() : "");
                afterDiff.put("status", saved.getStatus() != null ? saved.getStatus().name() : "");
            }
            if (paymentStatusChanged) {
                beforeDiff.put("paymentStatus", previousPaymentStatus != null ? previousPaymentStatus.name() : "");
                afterDiff.put("paymentStatus", saved.getPaymentStatus() != null ? saved.getPaymentStatus().name() : "");
            }
            if (adminFieldsChanged) {
                afterDiff.put("adminFieldsUpdated", true);
            }
            trackingService.recordServerEvent(
                    orgId, saved.getForm().getId(), saved.getFormVersion().getId(), saved.getId(),
                    TrackingCategory.STAFF_REVIEW,
                    statusChanged ? "submission.status_changed" : "submission.admin_fields_updated",
                    "SUBMISSION", saved.getId().toString(), adminUserId, "ADMIN",
                    objectMapper.valueToTree(beforeDiff),
                    objectMapper.valueToTree(afterDiff),
                    null);
        }
        return toAdminDto(saved);
    }

    private String computeEsignSha256(UUID submissionId) {
        if (submissionId == null) {
            return null;
        }
        List<String> hashes = signedAgreementRepository.findBySubmissionId(submissionId).stream()
                .map(SignedAgreement::getSnapshotHash)
                .filter(h -> h != null && !h.isBlank())
                .sorted()
                .toList();
        if (hashes.isEmpty()) {
            return null;
        }
        if (hashes.size() == 1) {
            return hashes.get(0);
        }
        return esignAgreementService.sha256Hex(String.join("|", hashes));
    }

    private void enforceQuotasWithLock(
            RegistrationForm form,
            RegistrationFormVersion version,
            String accountUserId,
            String participantKey) {

        FormAccountQuota quota = quotaRepository.findForUpdate(form.getId(), accountUserId)
                .orElseGet(() -> quotaRepository.saveAndFlush(FormAccountQuota.builder()
                        .form(form)
                        .accountUserId(accountUserId)
                        .build()));

        Integer configMaxPerAccount = version.getConfigJson() != null && version.getConfigJson().hasNonNull("maxPerAccount")
                ? version.getConfigJson().get("maxPerAccount").asInt()
                : null;
        Integer effectiveMax = quota.getOverrideMaxSubmissions() != null
                ? quota.getOverrideMaxSubmissions()
                : configMaxPerAccount;

        if (effectiveMax != null) {
            long currentCount = submissionRepository.countByFormIdAndAccountUserIdAndStatusIn(
                    form.getId(), accountUserId, QUOTA_COUNTED_STATUSES);
            if (currentCount >= effectiveMax) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Account registration limit reached (" + currentCount + " of " + effectiveMax + " used)");
            }
        }

        Integer maxPerParticipant = version.getConfigJson() != null && version.getConfigJson().hasNonNull("maxPerParticipant")
                ? version.getConfigJson().get("maxPerParticipant").asInt()
                : null;
        if (maxPerParticipant != null) {
            long partCount = submissionRepository.countByFormIdAndParticipantKeyAndStatusIn(
                    form.getId(), participantKey, QUOTA_COUNTED_STATUSES);
            if (partCount >= maxPerParticipant) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Participant registration limit reached (" + partCount + " of " + maxPerParticipant + " used)");
            }
        }
    }

    private void enforceOwnership(RegistrationSubmission submission, String currentUserId) {
        if (currentUserId == null || !submission.getAccountUserId().equals(currentUserId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You do not have permission to access this submission");
        }
    }

    private void rejectProtectedFields(Map<String, Object> unknownFields) {
        if (unknownFields == null || unknownFields.isEmpty()) return;
        for (String key : unknownFields.keySet()) {
            if (FORBIDDEN_PUBLIC_FIELDS.contains(key)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Protected field '" + key + "' cannot be set on public endpoints");
            }
        }
    }

    private String resolveParticipantKey(String explicitKey, String currentUserId, JsonNode profile) {
        if (explicitKey != null && !explicitKey.isBlank()) {
            return explicitKey.trim();
        }
        String first = profile != null ? profile.path("firstName").asText("").trim() : "";
        String last = profile != null ? profile.path("lastName").asText("").trim() : "";
        String dob = profile != null ? profile.path("dob").asText("").trim() : "";
        if (!first.isEmpty() || !last.isEmpty()) {
            return (currentUserId + ":" + first + ":" + last + ":" + dob).toLowerCase();
        }
        return currentUserId;
    }

    private void writeAuditLog(UUID orgId, UUID submissionId, String actor, String action, JsonNode before, JsonNode after) {
        auditLogRepository.save(RegistrationAuditLog.builder()
                .orgId(orgId)
                .submissionId(submissionId)
                .actorUserId(actor)
                .action(action)
                .beforeJson(before)
                .afterJson(after)
                .build());
    }

    private void enqueueOutbox(RegistrationSubmission submission, String eventType) {
        RegistrationOutbox outbox = outboxRepository.save(RegistrationOutbox.builder()
                .orgId(submission.getOrgId())
                .submissionId(submission.getId())
                .eventType(eventType)
                .payloadJson(objectMapper.valueToTree(Map.of(
                        "submissionId", submission.getId(),
                        "formId", submission.getForm().getId(),
                        "status", submission.getStatus().name()
                )))
                .status(OutboxStatus.PENDING)
                .nextAttemptAtUtc(OffsetDateTime.now(clock))
                .build());
        cloudTasksService.enqueueOutboxTask(outbox.getId());
        if (!cloudTasksService.isTasksEnabled()) {
            eventPublisher.publishEvent(new OutboxEnqueuedEvent(outbox.getId()));
        }
    }

    private String generateConfirmationCode() {
        StringBuilder sb = new StringBuilder("REG-");
        for (int i = 0; i < 6; i++) {
            sb.append(CODE_CHARS.charAt(RANDOM.nextInt(CODE_CHARS.length())));
        }
        return sb.toString();
    }

    private PublicSubmissionResponseDto toPublicDto(RegistrationSubmission s) {
        List<SignedAgreement> signed = signedAgreementRepository.findBySubmissionId(s.getId());
        EsignAgreementService.WaiverSummary waiverSummary = esignAgreementService.computeWaiverSummary(s, signed);
        return PublicSubmissionResponseDto.builder()
                .id(s.getId())
                .orgId(s.getOrgId())
                .formId(s.getForm().getId())
                .formVersionId(s.getFormVersion().getId())
                .formSlug(s.getForm().getSlug())
                .formTitle(s.getForm().getTitle())
                .formMode(s.getForm().getFormMode())
                .accountUserId(s.getAccountUserId())
                .participantKey(s.getParticipantKey())
                .participantProfileJson(s.getParticipantProfileJson())
                .answersJson(s.getAnswersJson())
                .appliedWindowId(s.getAppliedWindowId())
                .feeSnapshotJson(s.getFeeSnapshotJson())
                .totalFeeCents(s.getTotalFeeCents())
                .pricingBreakdown(parsePricingBreakdown(s.getPricingBreakdownJson()))
                .merchandiseItems(mapSubmissionMerchandise(s.getId()))
                .paymentStatus(s.getPaymentStatus())
                .status(s.getStatus())
                .confirmationCode(s.getConfirmationCode())
                .activeRoles(registrationRoleService.extractVisibleToRoles(s.getActiveRolesJson()))
                .appliedLinkCode(s.getAppliedLinkCode())
                .selections(mapSelections(s.getId()))
                .signedAgreements(mapAgreements(signed))
                .waiverStatus(waiverSummary.waiverStatus())
                .enforcementPolicy(waiverSummary.enforcementPolicy())
                .createdAtUtc(s.getCreatedAtUtc())
                .updatedAtUtc(s.getUpdatedAtUtc())
                .submittedAtUtc(s.getSubmittedAtUtc())
                .cancelledAtUtc(s.getCancelledAtUtc())
                .build();
    }

    private AdminSubmissionResponseDto toAdminDto(RegistrationSubmission s) {
        List<SignedAgreement> signed = signedAgreementRepository.findBySubmissionId(s.getId());
        EsignAgreementService.WaiverSummary waiverSummary = esignAgreementService.computeWaiverSummary(s, signed);
        return AdminSubmissionResponseDto.builder()
                .id(s.getId())
                .orgId(s.getOrgId())
                .formId(s.getForm().getId())
                .formVersionId(s.getFormVersion().getId())
                .accountUserId(s.getAccountUserId())
                .participantKey(s.getParticipantKey())
                .participantProfileJson(s.getParticipantProfileJson())
                .answersJson(s.getAnswersJson())
                .adminFieldsJson(s.getAdminFieldsJson())
                .appliedWindowId(s.getAppliedWindowId())
                .feeSnapshotJson(s.getFeeSnapshotJson())
                .totalFeeCents(s.getTotalFeeCents())
                .pricingBreakdown(parsePricingBreakdown(s.getPricingBreakdownJson()))
                .merchandiseItems(mapSubmissionMerchandise(s.getId()))
                .paymentStatus(s.getPaymentStatus())
                .syncStatus(s.getSyncStatus())
                .status(s.getStatus())
                .confirmationCode(s.getConfirmationCode())
                .activeRoles(registrationRoleService.extractVisibleToRoles(s.getActiveRolesJson()))
                .appliedLinkCode(s.getAppliedLinkCode())
                .selections(mapSelections(s.getId()))
                .signedAgreements(mapAgreements(signed))
                .waiverStatus(waiverSummary.waiverStatus())
                .enforcementPolicy(waiverSummary.enforcementPolicy())
                .createdAtUtc(s.getCreatedAtUtc())
                .updatedAtUtc(s.getUpdatedAtUtc())
                .submittedAtUtc(s.getSubmittedAtUtc())
                .cancelledAtUtc(s.getCancelledAtUtc())
                .build();
    }

    private List<SelectionResponseDto> mapSelections(UUID submissionId) {
        return selectionRepository.findBySubmissionId(submissionId).stream()
                .map(sel -> SelectionResponseDto.builder()
                        .id(sel.getId())
                        .optionId(sel.getOption().getId())
                        .optionType(sel.getOption().getOptionType())
                        .label(sel.getOption().getLabel())
                        .status(sel.getStatus())
                        .build())
                .toList();
    }

    private void persistSubmissionMerchandise(RegistrationSubmission submission, PricingBreakdownDto breakdown) {
        submissionMerchandiseRepository.deleteBySubmissionId(submission.getId());
        if (breakdown == null || breakdown.getMerchandiseLines() == null || breakdown.getMerchandiseLines().isEmpty()) {
            return;
        }
        for (PricingBreakdownDto.MerchandiseLinePricingDto line : breakdown.getMerchandiseLines()) {
            RegistrationMerchandise merchRef = merchandiseRepository.getReferenceById(line.getMerchandiseId());
            submissionMerchandiseRepository.save(RegistrationSubmissionMerchandise.builder()
                    .submission(submission)
                    .merchandise(merchRef)
                    .subOperationId(line.getSubOperationId())
                    .variantLabel(line.getVariantLabel())
                    .quantity(line.getQuantity())
                    .unitPriceCents(line.getUnitPriceCents())
                    .lineTotalCents(line.getLineTotalCents())
                    .isTaxable(line.isTaxable())
                    .build());
        }
    }

    private List<SubmissionMerchandiseResponseDto> mapSubmissionMerchandise(UUID submissionId) {
        return submissionMerchandiseRepository.findBySubmissionId(submissionId).stream()
                .map(m -> SubmissionMerchandiseResponseDto.builder()
                        .id(m.getId())
                        .merchandiseId(m.getMerchandise().getId())
                        .merchandiseName(m.getMerchandise().getName())
                        .subOperationId(m.getSubOperationId())
                        .variantLabel(m.getVariantLabel())
                        .quantity(m.getQuantity())
                        .unitPriceCents(m.getUnitPriceCents())
                        .lineTotalCents(m.getLineTotalCents())
                        .isTaxable(m.getIsTaxable())
                        .build())
                .toList();
    }

    private PricingBreakdownDto parsePricingBreakdown(JsonNode json) {
        if (json == null || json.isNull() || json.isMissingNode()) {
            return null;
        }
        try {
            return objectMapper.treeToValue(json, PricingBreakdownDto.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String extractEmail(JsonNode profileJson) {
        if (profileJson == null || !profileJson.isObject()) {
            return null;
        }
        String email = profileJson.path("email").asText("").trim();
        return email.isEmpty() ? null : email;
    }

    private record ConvergedEvaluationResult(
            ConditionalLogicEvaluator.EvaluationResult eval,
            List<String> finalActiveRoles,
            List<String> earnedQuestionRoles) {}

    private ConvergedEvaluationResult evaluateWithRoleConvergence(
            RegistrationForm form,
            RegistrationFormVersion version,
            JsonNode participantProfileJson,
            JsonNode rawAnswers,
            List<String> baseRoles,
            boolean enforceRequired) {
        Set<String> currentRoles = new LinkedHashSet<>(baseRoles != null ? baseRoles : List.of());
        List<String> earnedQuestionRoles = List.of();
        ConditionalLogicEvaluator.EvaluationResult eval = null;
        List<RegistrationOption> versionOptions = form.getFormMode() == FormMode.COMPETITION_CATEGORIES
                ? optionRepository.findByFormVersionIdOrderBySortOrderAsc(version.getId())
                : List.of();
        JsonNode effectiveSchema = RegistrationFormService.withTournamentAutoFields(
                form, versionOptions, version.getSchemaJson(), version.getConfigJson(), objectMapper);

        for (int i = 0; i < 10; i++) {
            eval = conditionalLogicEvaluator.evaluateAndSanitize(
                    effectiveSchema,
                    version.getLogicRulesJson(),
                    version.getConfigJson(),
                    form.getEventTimezone(),
                    participantProfileJson,
                    rawAnswers,
                    false,
                    currentRoles);

            Set<String> candidateCodes = extractQuestionAssignedRoles(
                    form, version, eval.sanitizedAnswers(), participantProfileJson, eval.visibleFieldIds());
            earnedQuestionRoles = registrationRoleService.resolveValidRoleCodes(form, candidateCodes);

            Set<String> nextRoles = new LinkedHashSet<>(baseRoles != null ? baseRoles : List.of());
            nextRoles.addAll(earnedQuestionRoles);
            if (nextRoles.equals(currentRoles)) {
                break;
            }
            currentRoles = nextRoles;
        }

        if (enforceRequired) {
            eval = conditionalLogicEvaluator.evaluateAndSanitize(
                    effectiveSchema,
                    version.getLogicRulesJson(),
                    version.getConfigJson(),
                    form.getEventTimezone(),
                    participantProfileJson,
                    rawAnswers,
                    true,
                    currentRoles);
            validateTournamentRankAnswer(form, eval.sanitizedAnswers());
            validateTournamentWeightAndHeightAnswers(form, versionOptions, version.getConfigJson(), eval.sanitizedAnswers());
        }

        return new ConvergedEvaluationResult(eval, List.copyOf(currentRoles), earnedQuestionRoles);
    }

    private Set<String> extractQuestionAssignedRoles(
            RegistrationForm form,
            RegistrationFormVersion version,
            JsonNode answersJson,
            JsonNode participantProfileJson,
            Set<String> visibleFieldIds) {
        JsonNode schemaJson = version.getSchemaJson();
        if (schemaJson == null || !schemaJson.isObject()) {
            return Set.of();
        }
        JsonNode fieldsNode = schemaJson.get("fields");
        if (fieldsNode == null || !fieldsNode.isArray()) {
            return Set.of();
        }
        Set<String> roleCodes = new LinkedHashSet<>();
        for (JsonNode field : fieldsNode) {
            String type = field.path("type").asText("").trim().toLowerCase(Locale.ROOT);
            String fieldId = field.path("id").asText("").trim();
            if (fieldId.isEmpty() || (visibleFieldIds != null && !visibleFieldIds.contains(fieldId))) {
                continue;
            }

            JsonNode roleAssignments = field.get("roleAssignments");
            if (CHOICE_FIELD_TYPES.contains(type) && roleAssignments != null && !roleAssignments.isNull()
                    && answersJson != null && answersJson.hasNonNull(fieldId)) {
                List<String> selectedValues = extractAnswerValues(answersJson.get(fieldId));
                if (!selectedValues.isEmpty()) {
                    if (roleAssignments.isObject()) {
                        for (String val : selectedValues) {
                            JsonNode mapped = roleAssignments.get(val);
                            if (mapped == null && ("true".equalsIgnoreCase(val) || "yes".equalsIgnoreCase(val))) {
                                for (Map.Entry<String, JsonNode> entry : roleAssignments.properties()) {
                                    if (entry.getKey().equalsIgnoreCase(val)) {
                                        mapped = entry.getValue();
                                        break;
                                    }
                                }
                            }
                            collectRoleCodes(mapped, roleCodes);
                        }
                    } else if (roleAssignments.isArray()) {
                        Set<String> selectedSet = new HashSet<>(selectedValues);
                        for (JsonNode entry : roleAssignments) {
                            String optionVal = entry.path("optionValue").asText("").trim();
                            if (!optionVal.isEmpty() && selectedSet.contains(optionVal)) {
                                collectRoleCodes(entry.get("roleCodes"), roleCodes);
                            }
                        }
                    }
                }
            }

            JsonNode ageRoleAssignments = field.get("ageRoleAssignments");
            if (isDobField(field) && ageRoleAssignments != null && ageRoleAssignments.isArray() && !ageRoleAssignments.isEmpty()) {
                String dobText = resolveDobTextForField(fieldId, answersJson, participantProfileJson);
                if (dobText != null) {
                    LocalDate dob = parseDob(dobText);
                    Integer age = conditionalLogicEvaluator.calculateAgeAtEventDate(
                            dob, version.getConfigJson(), form.getEventTimezone());
                    if (age != null) {
                        for (JsonNode rule : ageRoleAssignments) {
                            if (matchesAgeRule(age, rule)) {
                                collectRoleCodes(rule.get("roleCodes"), roleCodes);
                            }
                        }
                    }
                }
            }
        }
        return roleCodes;
    }

    private boolean isDobField(JsonNode field) {
        String type = field.path("type").asText("").trim().toLowerCase(Locale.ROOT);
        if (!"date".equals(type)) {
            return false;
        }
        String category = field.path("category").asText("").trim().toLowerCase(Locale.ROOT);
        if (containsDobToken(category)) {
            return true;
        }
        String id = field.path("id").asText("").trim().toLowerCase(Locale.ROOT);
        String label = field.path("label").asText("").trim().toLowerCase(Locale.ROOT);
        return containsDobToken(id) || containsDobToken(label);
    }

    private boolean containsDobToken(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        String normalized = value.replaceAll("[\\s_-]+", "");
        return normalized.contains("dob")
                || normalized.contains("dateofbirth")
                || normalized.contains("birthdate");
    }

    private String resolveDobTextForField(String fieldId, JsonNode answersJson, JsonNode participantProfileJson) {
        if (!fieldId.isEmpty() && answersJson != null && answersJson.hasNonNull(fieldId)) {
            String text = answersJson.get(fieldId).asText("").trim();
            if (!text.isEmpty()) {
                return text;
            }
        }
        if (participantProfileJson != null && participantProfileJson.isObject()) {
            for (String key : List.of("dateOfBirth", "dob")) {
                if (participantProfileJson.hasNonNull(key)) {
                    String text = participantProfileJson.get(key).asText("").trim();
                    if (!text.isEmpty()) {
                        return text;
                    }
                }
            }
        }
        return null;
    }

    private boolean matchesAgeRule(int age, JsonNode rule) {
        if (rule == null || !rule.isObject()) {
            return false;
        }
        String rawOp = rule.path("operator").asText("").trim().toLowerCase(Locale.ROOT);
        return switch (rawOp) {
            case "gt", ">" -> rule.hasNonNull("age") && age > rule.get("age").asInt();
            case "lt", "<" -> rule.hasNonNull("age") && age < rule.get("age").asInt();
            case "eq", "=" -> rule.hasNonNull("age") && age == rule.get("age").asInt();
            case "gte", ">=" -> rule.hasNonNull("age") && age >= rule.get("age").asInt();
            case "lte", "<=" -> rule.hasNonNull("age") && age <= rule.get("age").asInt();
            case "between" -> rule.hasNonNull("minAge") && rule.hasNonNull("maxAge")
                    && age >= rule.get("minAge").asInt() && age <= rule.get("maxAge").asInt();
            default -> false;
        };
    }

    private List<String> extractAnswerValues(JsonNode answerNode) {
        if (answerNode == null || answerNode.isNull()) {
            return List.of();
        }
        if (answerNode.isBoolean()) {
            return answerNode.asBoolean() ? List.of("true", "yes") : List.of("false", "no");
        }
        List<String> values = new ArrayList<>();
        if (answerNode.isArray()) {
            for (JsonNode item : answerNode) {
                if (item != null && !item.isNull()) {
                    String text = item.asText("").trim();
                    if (!text.isEmpty()) {
                        values.add(text);
                    }
                }
            }
        } else {
            String text = answerNode.asText("").trim();
            if (!text.isEmpty()) {
                values.add(text);
            }
        }
        return values;
    }

    private void collectRoleCodes(JsonNode node, Set<String> target) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                if (item != null && !item.isNull()) {
                    String code = item.asText("").trim();
                    if (!code.isEmpty()) {
                        target.add(code);
                    }
                }
            }
        } else if (node.isTextual()) {
            String code = node.asText("").trim();
            if (!code.isEmpty()) {
                target.add(code);
            }
        }
    }

    private void validateJobAgeLimits(
            RegistrationOption option,
            JsonNode answersJson,
            JsonNode participantProfileJson,
            RegistrationFormVersion version,
            RegistrationForm form) {
        RegistrationJob job = option.getJob();
        if (job == null || (job.getMinAge() == null && job.getMaxAge() == null)) {
            return;
        }
        LocalDate dob = extractDobFromAnswers(version.getSchemaJson(), answersJson);
        if (dob == null && participantProfileJson != null && participantProfileJson.isObject()) {
            for (String key : List.of("dateOfBirth", "dob")) {
                if (participantProfileJson.hasNonNull(key)) {
                    String text = participantProfileJson.get(key).asText("").trim();
                    if (!text.isEmpty()) {
                        dob = parseDob(text);
                        break;
                    }
                }
            }
        }
        if (dob == null) {
            return;
        }
        Integer age = conditionalLogicEvaluator.calculateAgeAtEventDate(
                dob, version.getConfigJson(), form.getEventTimezone());
        if (age == null) {
            return;
        }
        if (job.getMinAge() != null && age < job.getMinAge()) {
            throw new IllegalArgumentException(
                    "You must be at least " + job.getMinAge() + " years old for job: " + job.getTitle());
        }
        if (job.getMaxAge() != null && age > job.getMaxAge()) {
            throw new IllegalArgumentException(
                    "You must be at most " + job.getMaxAge() + " years old for job: " + job.getTitle());
        }
    }

    private LocalDate extractDobFromAnswers(JsonNode schemaJson, JsonNode answersJson) {
        if (answersJson == null || !answersJson.isObject()) {
            return null;
        }
        if (schemaJson != null && schemaJson.has("fields") && schemaJson.get("fields").isArray()) {
            for (JsonNode field : schemaJson.get("fields")) {
                String id = field.path("id").asText("").trim();
                String category = field.path("category").asText("").trim().toUpperCase(Locale.ROOT);
                String lowerId = id.toLowerCase(Locale.ROOT);
                boolean isDobField = "DOB".equals(category)
                        || "DATE_OF_BIRTH".equals(category)
                        || lowerId.contains("dob")
                        || lowerId.contains("date_of_birth")
                        || lowerId.contains("dateofbirth");
                if (isDobField && !id.isEmpty() && answersJson.hasNonNull(id)) {
                    String text = answersJson.get(id).asText("").trim();
                    if (!text.isEmpty()) {
                        return parseDob(text);
                    }
                }
            }
        }
        for (Map.Entry<String, JsonNode> entry : answersJson.properties()) {
            String lowerKey = entry.getKey().toLowerCase(Locale.ROOT);
            if (lowerKey.contains("dob") || lowerKey.contains("date_of_birth") || lowerKey.contains("dateofbirth")) {
                if (entry.getValue() != null && !entry.getValue().isNull()) {
                    String text = entry.getValue().asText("").trim();
                    if (!text.isEmpty()) {
                        return parseDob(text);
                    }
                }
            }
        }
        return null;
    }

    private LocalDate parseDob(String text) {
        try {
            String normalized = (text.length() >= 10 && text.charAt(4) == '-' && text.charAt(7) == '-')
                    ? text.substring(0, 10)
                    : text;
            return LocalDate.parse(normalized);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid date of birth format: " + text);
        }
    }

    private void validateTournamentRankAnswer(RegistrationForm form, JsonNode sanitizedAnswers) {
        if (form == null || form.getFormMode() != FormMode.COMPETITION_CATEGORIES) {
            return;
        }
        List<String> allowedRanks = RegistrationFormService.resolveTournamentRanksList(form);
        if (allowedRanks.isEmpty()) {
            return;
        }
        String submittedRank = null;
        if (sanitizedAnswers != null && sanitizedAnswers.isObject()) {
            for (String key : List.of("rank", "Rank")) {
                if (sanitizedAnswers.hasNonNull(key)) {
                    String val = sanitizedAnswers.get(key).asText("").trim();
                    if (!val.isEmpty()) {
                        submittedRank = val;
                        break;
                    }
                }
            }
        }
        if (submittedRank == null) {
            throw new IllegalArgumentException("Rank is required for this tournament registration.");
        }
        final String rankLower = submittedRank.toLowerCase(Locale.ROOT);
        boolean matches = allowedRanks.stream().anyMatch(r -> r.toLowerCase(Locale.ROOT).equals(rankLower));
        if (!matches) {
            throw new IllegalArgumentException(
                    "Selected rank '" + submittedRank + "' is not one of the tournament's configured ranks.");
        }
    }

    static void validateTournamentWeightAndHeightAnswers(
            RegistrationForm form,
            List<RegistrationOption> versionOptions,
            JsonNode configJson,
            JsonNode sanitizedAnswers) {
        if (form == null || form.getFormMode() != FormMode.COMPETITION_CATEGORIES) {
            return;
        }
        RegistrationFormService.DivisionAutoCriteria criteria =
                RegistrationFormService.resolveAutoCriteria(versionOptions, configJson);
        if (criteria.usesWeight()) {
            String weightVal = findAnswerText(sanitizedAnswers, "weight", "Weight");
            if (weightVal == null) {
                throw new IllegalArgumentException("Weight is required for this tournament registration.");
            }
            try {
                if (Double.parseDouble(weightVal) < 0) {
                    throw new IllegalArgumentException("Weight cannot be negative.");
                }
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Weight must be a valid number.");
            }
        }
        if (criteria.usesHeight()) {
            String heightVal = findAnswerText(sanitizedAnswers, "height", "Height");
            if (heightVal == null) {
                throw new IllegalArgumentException("Height is required for this tournament registration.");
            }
        }
    }

    private static String findAnswerText(JsonNode sanitizedAnswers, String... keys) {
        if (sanitizedAnswers == null || !sanitizedAnswers.isObject()) return null;
        for (String key : keys) {
            if (sanitizedAnswers.hasNonNull(key)) {
                String val = sanitizedAnswers.get(key).asText("").trim();
                if (!val.isEmpty()) return val;
            }
        }
        return null;
    }

    private List<SignedAgreementResponseDto> mapAgreements(List<SignedAgreement> signed) {
        return signed.stream()
                .map(sa -> {
                    AgreementTemplate tv = sa.getTemplateVersion();
                    return SignedAgreementResponseDto.builder()
                            .id(sa.getId())
                            .templateVersionId(tv.getId())
                            .templateKey(tv.getTemplateKey())
                            .templateVersion(tv.getVersion())
                            .templateType(tv.getType())
                            .templateTitle(tv.getTitle())
                            .participantId(sa.getParticipantId())
                            .participantName(sa.getParticipantName())
                            .isMinor(sa.getIsMinor())
                            .esignConsentAccepted(sa.getEsignConsentAccepted())
                            .minorAssentName(sa.getMinorAssentName())
                            .minorAssentAtUtc(sa.getMinorAssentAtUtc())
                            .signerName(sa.getSignerName())
                            .signerRelationship(sa.getSignerRelationship())
                            .snapshotHash(sa.getSnapshotHash())
                            .signedAtUtc(sa.getSignedAtUtc())
                            .build();
                })
                .toList();
    }
}
