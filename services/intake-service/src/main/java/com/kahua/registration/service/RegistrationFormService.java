package com.kahua.registration.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.kahua.registration.dto.*;
import com.kahua.registration.entity.*;
import com.kahua.registration.repository.*;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class RegistrationFormService {

    private static final Set<String> CHOICE_FIELD_TYPES = Set.of("select", "multi-select", "radio", "checkbox");

    private final RegistrationFormRepository formRepository;
    private final RegistrationFormVersionRepository versionRepository;
    private final RegistrationJobRepository jobRepository;
    private final RegistrationOptionRepository optionRepository;
    private final AgreementTemplateRepository agreementTemplateRepository;
    private final FormAccountQuotaRepository quotaRepository;
    private final ConditionalLogicEvaluator conditionalLogicEvaluator;
    private final CutoffWindowEvaluator cutoffWindowEvaluator;
    private final EsignAgreementService esignAgreementService;
    private final RegistrationRoleService registrationRoleService;
    private final PayStructureAdminService payStructureAdminService;
    private final RegistrationSubOperationRepository subOperationRepository;
    private final RegistrationFeeRepository feeRepository;
    private final RegistrationMerchandiseRepository merchandiseRepository;
    private final RegistrationTaxConfigRepository taxConfigRepository;
    private final RegistrationSubmissionRepository submissionRepository;
    private final IntakeTrackingService trackingService;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public PublicFormResponseDto getPublicFormBySlug(String slug, boolean isAdminPreview) {
        return getPublicFormBySlug(slug, isAdminPreview, null, null, null);
    }

    @Transactional(readOnly = true)
    public PublicFormResponseDto getPublicFormBySlug(
            String slug,
            boolean isAdminPreview,
            String currentUserId,
            String linkCode,
            List<String> previewRoles) {
        RegistrationForm form = (isAdminPreview ? formRepository.findBySlug(slug) : formRepository.findBySlugAndIsActiveTrue(slug))
                .orElseThrow(() -> new EntityNotFoundException("Registration form not found: " + slug));

        List<RegistrationRoleDto> availableRoles = registrationRoleService.listRolesForForm(form.getOrgId(), form.getId());

        List<String> filterRoles = null;
        String appliedLinkCode = null;
        if (isAdminPreview) {
            if (previewRoles != null && !previewRoles.isEmpty()
                    && previewRoles.stream().noneMatch(r -> "ALL".equalsIgnoreCase(r.trim()))) {
                filterRoles = previewRoles.stream()
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList();
            }
        } else {
            RegistrationRoleService.ResolvedRolesResult resolved =
                    registrationRoleService.resolveActiveRoles(form, currentUserId, linkCode);
            filterRoles = resolved.activeRoles();
            appliedLinkCode = resolved.appliedLinkCode();
        }

        boolean live = cutoffWindowEvaluator.isFormLive(form);
        if (!live && !isAdminPreview) {
            return PublicFormResponseDto.builder()
                    .id(form.getId())
                    .orgId(form.getOrgId())
                    .slug(form.getSlug())
                    .title(form.getTitle())
                    .description(form.getDescription())
                    .detailsHtml(form.getDetailsHtml())
                    .formMode(form.getFormMode())
                    .externalEventId(form.getExternalEventId())
                    .tournamentId(form.getTournamentId())
                    .eventTimezone(form.getEventTimezone())
                    .goLiveAtUtc(form.getGoLiveAtUtc())
                    .isActive(form.getIsActive())
                    .live(false)
                    .previewAllowed(false)
                    .build();
        }

        RegistrationFormVersion versionToLoad = null;
        if (isAdminPreview) {
            // For admin preview, load draft version (version 0) if it exists, otherwise latest published version
            versionToLoad = versionRepository.findByFormIdAndVersion(form.getId(), 0)
                    .orElseGet(() -> versionRepository.findTopByFormIdOrderByVersionDesc(form.getId()).orElse(null));
        } else {
            // For public registration, only published versions (> 0) are accessible
            versionToLoad = versionRepository.findTopByFormIdAndVersionGreaterThanOrderByVersionDesc(form.getId(), 0)
                    .orElse(null);
        }

        if (versionToLoad == null) {
            if (!isAdminPreview) {
                return PublicFormResponseDto.builder()
                        .id(form.getId())
                        .orgId(form.getOrgId())
                        .slug(form.getSlug())
                        .title(form.getTitle())
                        .description(form.getDescription())
                        .detailsHtml(form.getDetailsHtml())
                        .formMode(form.getFormMode())
                        .externalEventId(form.getExternalEventId())
                        .eventTimezone(form.getEventTimezone())
                        .goLiveAtUtc(form.getGoLiveAtUtc())
                        .isActive(form.getIsActive())
                        .live(false)
                        .previewAllowed(false)
                        .build();
            }

            // In admin preview mode with no version saved yet, return empty schema so admin can preview without error
            return PublicFormResponseDto.builder()
                    .id(form.getId())
                    .orgId(form.getOrgId())
                    .slug(form.getSlug())
                    .title(form.getTitle())
                    .description(form.getDescription())
                    .detailsHtml(form.getDetailsHtml())
                    .formMode(form.getFormMode())
                    .externalEventId(form.getExternalEventId())
                    .tournamentId(form.getTournamentId())
                    .eventTimezone(form.getEventTimezone())
                    .goLiveAtUtc(form.getGoLiveAtUtc())
                    .isActive(form.getIsActive())
                    .live(live)
                    .previewAllowed(true)
                    .activeVersion(0)
                    .schemaJson(objectMapper.createObjectNode().set("fields", objectMapper.createArrayNode()))
                    .logicRulesJson(objectMapper.createArrayNode())
                    .configJson(objectMapper.createObjectNode())
                    .cutoffWindowsJson(objectMapper.createArrayNode())
                    .ranks(form.getRanksJson() != null ? form.getRanksJson() : List.of())
                    .rankCategories(form.getRankCategoriesJson() != null ? form.getRankCategoriesJson() : List.of())
                    .jobs(List.of())
                    .options(List.of())
                    .agreements(List.of())
                    .build();
        }

        CutoffWindowResultDto activeWindow = cutoffWindowEvaluator.resolveActiveWindow(versionToLoad.getCutoffWindowsJson());
        List<RegistrationJob> allJobs = jobRepository.findByFormVersionIdOrderBySortOrderAsc(versionToLoad.getId());
        List<RegistrationOption> allOptions = optionRepository.findByFormVersionIdOrderBySortOrderAsc(versionToLoad.getId());
        Set<String> allowedIds = !isAdminPreview && activeWindow != null && activeWindow.getAvailableOptionIds() != null
                ? Set.copyOf(activeWindow.getAvailableOptionIds())
                : null;
        final List<String> deliveryRoles;
        if (filterRoles == null) {
            deliveryRoles = null;
        } else if (!isAdminPreview) {
            Set<String> derivableRoles = extractDerivableRoleCodes(versionToLoad.getSchemaJson());
            if (derivableRoles.isEmpty()) {
                deliveryRoles = filterRoles;
            } else {
                Set<String> combined = new LinkedHashSet<>(filterRoles);
                combined.addAll(derivableRoles);
                deliveryRoles = List.copyOf(combined);
            }
        } else {
            deliveryRoles = filterRoles;
        }

        List<RegistrationOption> visibleOptions = allOptions.stream()
                .filter(opt -> allowedIds == null || allowedIds.contains(opt.getId().toString())
                        || (opt.getExternalRefId() != null && allowedIds.contains(opt.getExternalRefId())))
                .filter(opt -> deliveryRoles == null || registrationRoleService.isOptionVisibleToRoles(opt, deliveryRoles))
                .toList();

        List<PublicOptionDto> optionDtos = visibleOptions.stream()
                .map(this::toPublicOptionDto)
                .toList();
        List<PublicJobDto> jobDtos = buildPublicJobs(allJobs, visibleOptions, isAdminPreview);

        List<AgreementTemplateDto> agreements = esignAgreementService
                .resolveEffectiveActiveAgreements(form.getOrgId(), form.getId())
                .stream()
                .filter(a -> !"DISABLED".equalsIgnoreCase(a.getRequirementMode()))
                .filter(a -> deliveryRoles == null || registrationRoleService.isAgreementVisibleToRoles(a, deliveryRoles))
                .map(this::toAgreementTemplateDto)
                .toList();

        JsonNode schemaWithRank = withTournamentAutoFields(
                form, allOptions, versionToLoad.getSchemaJson(), versionToLoad.getConfigJson(), objectMapper);
        JsonNode sanitizedSchema = conditionalLogicEvaluator.stripHiddenFieldsFromSchema(
                schemaWithRank, versionToLoad.getLogicRulesJson(), deliveryRoles, isAdminPreview);

        Integer publishedVersion = versionRepository.findTopByFormIdAndVersionGreaterThanOrderByVersionDesc(form.getId(), 0)
                .map(RegistrationFormVersion::getVersion)
                .orElse(null);

        Integer activeVersion = publishedVersion != null ? publishedVersion : (isAdminPreview ? 0 : null);

        List<SubOperationDto> subOperations = subOperationRepository.findByFormVersionIdOrderBySortOrderAsc(versionToLoad.getId())
                .stream().map(payStructureAdminService::toSubOpDto).toList();
        List<RegistrationFeeDto> fees = (isAdminPreview
                ? feeRepository.findByFormVersionIdOrderBySortOrderAsc(versionToLoad.getId())
                : feeRepository.findByFormVersionIdAndIsActiveTrueOrderBySortOrderAsc(versionToLoad.getId()))
                .stream().map(payStructureAdminService::toFeeDto).toList();
        List<RegistrationMerchandiseDto> merchandise = (isAdminPreview
                ? merchandiseRepository.findByFormVersionIdOrderBySortOrderAsc(versionToLoad.getId())
                : merchandiseRepository.findByFormVersionIdAndIsActiveTrueOrderBySortOrderAsc(versionToLoad.getId()))
                .stream().map(payStructureAdminService::toMerchandiseDto).toList();
        RegistrationTaxConfigDto taxConfig = taxConfigRepository.findByFormVersionId(versionToLoad.getId())
                .map(payStructureAdminService::toTaxConfigDto)
                .orElse(null);

        return PublicFormResponseDto.builder()
                .id(form.getId())
                .orgId(form.getOrgId())
                .slug(form.getSlug())
                .title(form.getTitle())
                .description(form.getDescription())
                .detailsHtml(form.getDetailsHtml())
                .formMode(form.getFormMode())
                .externalEventId(form.getExternalEventId())
                .tournamentId(form.getTournamentId())
                .eventTimezone(form.getEventTimezone())
                .goLiveAtUtc(form.getGoLiveAtUtc())
                .isActive(form.getIsActive())
                .live(live)
                .previewAllowed(isAdminPreview)
                .activeVersionId(versionToLoad.getId())
                .activeVersion(activeVersion)
                .publishedVersion(publishedVersion)
                .schemaJson(sanitizedSchema)
                .logicRulesJson(versionToLoad.getLogicRulesJson())
                .configJson(versionToLoad.getConfigJson())
                .cutoffWindowsJson(versionToLoad.getCutoffWindowsJson())
                .ranks(form.getRanksJson() != null ? form.getRanksJson() : List.of())
                .rankCategories(form.getRankCategoriesJson() != null ? form.getRankCategoriesJson() : List.of())
                .activeWindow(activeWindow)
                .jobs(jobDtos)
                .options(optionDtos)
                .agreements(agreements)
                .activeRoles(filterRoles)
                .appliedLinkCode(appliedLinkCode)
                .availableRoles(availableRoles)
                .subOperations(subOperations)
                .fees(fees)
                .merchandise(merchandise)
                .taxConfig(taxConfig)
                .build();
    }

    @Transactional
    public RegistrationForm updateForm(UUID orgId, UUID formId, AdminFormUpdateRequestDto req) {
        RegistrationForm form = formRepository.findById(formId)
                .orElseThrow(() -> new EntityNotFoundException("Form not found: " + formId));
        if (!form.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Form belongs to another organization");
        }

        form.setTitle(req.getTitle().trim());
        form.setDescription(req.getDescription());
        form.setDetailsHtml(HtmlSanitizer.sanitize(req.getDetailsHtml()));
        if (req.getFormMode() != null) {
            form.setFormMode(req.getFormMode());
        }
        form.setExternalEventId(req.getExternalEventId().trim());
        if (req.getTournamentId() != null) {
            form.setTournamentId(req.getTournamentId());
        }
        if (req.getEventTimezone() != null && !req.getEventTimezone().isBlank()) {
            form.setEventTimezone(req.getEventTimezone().trim());
        }
        form.setGoLiveAtUtc(req.getGoLiveAtUtc());
        boolean wasActive = Boolean.TRUE.equals(form.getIsActive());
        if (req.getIsActive() != null) {
            form.setIsActive(req.getIsActive());
        }

        RegistrationForm saved = formRepository.save(form);
        boolean archived = wasActive && !Boolean.TRUE.equals(saved.getIsActive());
        trackingService.recordAdminEvent(orgId, saved.getId(), null,
                archived ? "form.archived" : "form.basics_updated",
                "FORM", saved.getId().toString(), null, null, null);
        return saved;
    }

    @Transactional
    public RegistrationForm createForm(UUID orgId, AdminFormCreateRequestDto req) {
        if (formRepository.findByOrgIdAndSlug(orgId, req.getSlug()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Slug already exists in organization: " + req.getSlug());
        }
        RegistrationForm form = RegistrationForm.builder()
                .orgId(orgId)
                .slug(req.getSlug().trim())
                .title(req.getTitle().trim())
                .description(req.getDescription())
                .detailsHtml(HtmlSanitizer.sanitize(req.getDetailsHtml()))
                .formMode(req.getFormMode())
                .externalEventId(req.getExternalEventId().trim())
                .tournamentId(req.getTournamentId())
                .eventTimezone(req.getEventTimezone() != null && !req.getEventTimezone().isBlank() ? req.getEventTimezone() : "America/Denver")
                .goLiveAtUtc(req.getGoLiveAtUtc())
                .isActive(req.getIsActive() != null ? req.getIsActive() : true)
                .build();
        RegistrationForm saved = formRepository.save(form);

        // Pre-initialize draft version 0
        RegistrationFormVersion draft = RegistrationFormVersion.builder()
                .form(saved)
                .version(0)
                .schemaJson(objectMapper.createObjectNode().set("fields", objectMapper.createArrayNode()))
                .logicRulesJson(objectMapper.createArrayNode())
                .configJson(objectMapper.createObjectNode())
                .cutoffWindowsJson(objectMapper.createArrayNode())
                .build();
        versionRepository.save(draft);

        trackingService.recordAdminEvent(orgId, saved.getId(), draft.getId(), "form.created",
                "FORM", saved.getId().toString(), null, null, null);

        return saved;
    }

    @Transactional
    public RegistrationFormVersion createFormVersion(UUID orgId, UUID formId, AdminFormVersionCreateRequestDto req) {
        RegistrationForm form = formRepository.findById(formId)
                .orElseThrow(() -> new EntityNotFoundException("Form not found: " + formId));
        if (!form.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Form belongs to another organization");
        }

        int nextVersion = versionRepository.findTopByFormIdAndVersionGreaterThanOrderByVersionDesc(formId, 0)
                .map(v -> v.getVersion() + 1)
                .orElse(1);

        conditionalLogicEvaluator.validateRoleVisibilityGuardrails(req.getSchemaJson(), req.getLogicRulesJson());
        validateRoleAssignments(req.getSchemaJson());

        RegistrationFormVersion version = RegistrationFormVersion.builder()
                .form(form)
                .version(nextVersion)
                .schemaJson(req.getSchemaJson() != null ? req.getSchemaJson() : objectMapper.createObjectNode())
                .logicRulesJson(req.getLogicRulesJson() != null ? req.getLogicRulesJson() : objectMapper.createArrayNode())
                .configJson(req.getConfigJson() != null ? req.getConfigJson() : objectMapper.createObjectNode())
                .cutoffWindowsJson(req.getCutoffWindowsJson() != null ? req.getCutoffWindowsJson() : objectMapper.createArrayNode())
                .build();

        RegistrationFormVersion savedVersion = versionRepository.save(version);
        RegistrationFormVersion draft = versionRepository.findByFormIdAndVersion(formId, 0).orElse(null);
        Map<UUID, RegistrationSubOperation> clonedSubOpMap = draft != null
                ? clonePayStructureFromVersion(draft, savedVersion)
                : Map.of();
        saveJobsAndOptionsForVersion(savedVersion, req.getJobs(), req.getOptions(), clonedSubOpMap);

        // Sync draft (version 0) to match published version
        if (draft == null) {
            draft = RegistrationFormVersion.builder().form(form).version(0).build();
        }
        draft.setSchemaJson(savedVersion.getSchemaJson());
        draft.setLogicRulesJson(savedVersion.getLogicRulesJson());
        draft.setConfigJson(savedVersion.getConfigJson());
        draft.setCutoffWindowsJson(savedVersion.getCutoffWindowsJson());
        RegistrationFormVersion savedDraft = versionRepository.save(draft);
        optionRepository.deleteByFormVersionId(savedDraft.getId());
        jobRepository.deleteByFormVersionId(savedDraft.getId());
        saveJobsAndOptionsForVersion(savedDraft, req.getJobs(), req.getOptions());

        ObjectNode meta = objectMapper.createObjectNode();
        meta.put("version", savedVersion.getVersion());
        trackingService.recordAdminEvent(orgId, form.getId(), savedVersion.getId(), "form.version_stamped",
                "FORM_VERSION", savedVersion.getId().toString(), null, null, meta);

        return savedVersion;
    }

    @Transactional
    public PublicFormResponseDto saveForm(UUID orgId, UUID formId, AdminFormSaveRequestDto req) {
        RegistrationForm form = formRepository.findById(formId)
                .orElseThrow(() -> new EntityNotFoundException("Form not found: " + formId));
        if (!form.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Form belongs to another organization");
        }

        if (req.getExpectedUpdatedAtUtc() != null && form.getUpdatedAtUtc() != null) {
            long skewMillis = Math.abs(java.time.Duration.between(req.getExpectedUpdatedAtUtc(), form.getUpdatedAtUtc()).toMillis());
            if (skewMillis > 1000L) {
                throw new FormConcurrencyConflictException(
                        "Form was modified by another session",
                        form.getUpdatedAtUtc());
            }
        }

        if (req.getTitle() != null && !req.getTitle().isBlank()) {
            form.setTitle(req.getTitle().trim());
        }
        if (req.getDescription() != null) {
            form.setDescription(req.getDescription());
        }
        if (req.getDetailsHtml() != null) {
            form.setDetailsHtml(HtmlSanitizer.sanitize(req.getDetailsHtml()));
        }
        if (req.getFormMode() != null) {
            form.setFormMode(req.getFormMode());
        }
        if (req.getExternalEventId() != null && !req.getExternalEventId().isBlank()) {
            form.setExternalEventId(req.getExternalEventId().trim());
        }
        if (req.getTournamentId() != null) {
            form.setTournamentId(req.getTournamentId());
        }
        if (req.getEventTimezone() != null && !req.getEventTimezone().isBlank()) {
            form.setEventTimezone(req.getEventTimezone().trim());
        }
        if (req.getGoLiveAtUtc() != null) {
            form.setGoLiveAtUtc(req.getGoLiveAtUtc());
        }
        boolean wasActive = Boolean.TRUE.equals(form.getIsActive());
        if (req.getIsActive() != null) {
            form.setIsActive(req.getIsActive());
        }
        if (form.getFormMode() == FormMode.COMPETITION_CATEGORIES) {
            boolean hasRanksInput = req.getRanks() != null;
            boolean hasCategoriesInput = req.getRankCategories() != null;
            if (hasCategoriesInput && !hasRanksInput && req.getRankCategories().isEmpty()) {
                throw new IllegalArgumentException(
                        "Tournament must include at least one rank category with at least one rank.");
            }
            if (hasRanksInput || hasCategoriesInput) {
                List<String> rawRanks = hasRanksInput ? req.getRanks() : form.getRanksJson();
                List<RankCategoryDto> rawCategories = hasCategoriesInput ? req.getRankCategories() : form.getRankCategoriesJson();
                List<String> normalizedRanks = validateAndNormalizeTournamentRanks(rawRanks, rawCategories);
                form.setRanksJson(normalizedRanks);
                if (hasCategoriesInput) {
                    form.setRankCategoriesJson(
                            validateAndNormalizeTournamentRankCategories(req.getRankCategories(), normalizedRanks));
                } else if (form.getRankCategoriesJson() != null && !form.getRankCategoriesJson().isEmpty()) {
                    form.setRankCategoriesJson(
                            validateAndNormalizeTournamentRankCategories(form.getRankCategoriesJson(), normalizedRanks));
                } else {
                    form.setRankCategoriesJson(List.of());
                }
            } else if (Boolean.TRUE.equals(req.getPublish())) {
                List<String> normalizedRanks = validateAndNormalizeTournamentRanks(
                        form.getRanksJson(), form.getRankCategoriesJson());
                form.setRanksJson(normalizedRanks);
                form.setRankCategoriesJson(
                        validateAndNormalizeTournamentRankCategories(form.getRankCategoriesJson(), normalizedRanks));
            }
        } else {
            if (req.getRanks() != null) {
                form.setRanksJson(normalizeStringListCaseInsensitive(req.getRanks()));
            }
            if (req.getRankCategories() != null) {
                form.setRankCategoriesJson(normalizeRankCategories(req.getRankCategories()));
            }
        }
        formRepository.save(form);

        boolean hasContent = req.getSchemaJson() != null || req.getLogicRulesJson() != null
                || req.getConfigJson() != null || req.getCutoffWindowsJson() != null
                || req.getJobs() != null || req.getOptions() != null;

        RegistrationFormVersion trackedVersion = null;
        Integer publishedVersionNum = null;
        boolean didPublish = false;
        if (hasContent) {
            conditionalLogicEvaluator.validateRoleVisibilityGuardrails(req.getSchemaJson(), req.getLogicRulesJson());
        validateRoleAssignments(req.getSchemaJson());
            if (Boolean.TRUE.equals(req.getPublish())) {
                didPublish = true;
                // Publish new official version
                int nextVersion = versionRepository.findTopByFormIdAndVersionGreaterThanOrderByVersionDesc(formId, 0)
                        .map(v -> v.getVersion() + 1)
                        .orElse(1);

                RegistrationFormVersion version = RegistrationFormVersion.builder()
                        .form(form)
                        .version(nextVersion)
                        .schemaJson(req.getSchemaJson() != null ? req.getSchemaJson() : objectMapper.createObjectNode())
                        .logicRulesJson(req.getLogicRulesJson() != null ? req.getLogicRulesJson() : objectMapper.createArrayNode())
                        .configJson(req.getConfigJson() != null ? req.getConfigJson() : objectMapper.createObjectNode())
                        .cutoffWindowsJson(req.getCutoffWindowsJson() != null ? req.getCutoffWindowsJson() : objectMapper.createArrayNode())
                        .build();
                RegistrationFormVersion savedVersion = versionRepository.save(version);
                trackedVersion = savedVersion;
                publishedVersionNum = savedVersion.getVersion();
                RegistrationFormVersion draft = versionRepository.findByFormIdAndVersion(formId, 0).orElse(null);
                Map<UUID, RegistrationSubOperation> clonedSubOpMap = draft != null
                        ? clonePayStructureFromVersion(draft, savedVersion)
                        : Map.of();
                saveJobsAndOptionsForVersion(savedVersion, req.getJobs(), req.getOptions(), clonedSubOpMap);

                // Also update draft (version 0) to match the published version
                if (draft == null) {
                    draft = RegistrationFormVersion.builder().form(form).version(0).build();
                }
                draft.setSchemaJson(savedVersion.getSchemaJson());
                draft.setLogicRulesJson(savedVersion.getLogicRulesJson());
                draft.setConfigJson(savedVersion.getConfigJson());
                draft.setCutoffWindowsJson(savedVersion.getCutoffWindowsJson());
                RegistrationFormVersion savedDraft = versionRepository.save(draft);
                optionRepository.deleteByFormVersionId(savedDraft.getId());
                jobRepository.deleteByFormVersionId(savedDraft.getId());
                saveJobsAndOptionsForVersion(savedDraft, req.getJobs(), req.getOptions());
            } else {
                // Save working draft (version 0) without publishing
                RegistrationFormVersion draft = versionRepository.findByFormIdAndVersion(formId, 0).orElse(null);
                if (draft == null) {
                    draft = RegistrationFormVersion.builder()
                            .form(form)
                            .version(0)
                            .schemaJson(req.getSchemaJson() != null ? req.getSchemaJson() : objectMapper.createObjectNode())
                            .logicRulesJson(req.getLogicRulesJson() != null ? req.getLogicRulesJson() : objectMapper.createArrayNode())
                            .configJson(req.getConfigJson() != null ? req.getConfigJson() : objectMapper.createObjectNode())
                            .cutoffWindowsJson(req.getCutoffWindowsJson() != null ? req.getCutoffWindowsJson() : objectMapper.createArrayNode())
                            .build();
                } else {
                    if (req.getSchemaJson() != null) draft.setSchemaJson(req.getSchemaJson());
                    if (req.getLogicRulesJson() != null) draft.setLogicRulesJson(req.getLogicRulesJson());
                    if (req.getConfigJson() != null) draft.setConfigJson(req.getConfigJson());
                    if (req.getCutoffWindowsJson() != null) draft.setCutoffWindowsJson(req.getCutoffWindowsJson());
                }
                RegistrationFormVersion savedDraft = versionRepository.save(draft);
                trackedVersion = savedDraft;

                if (req.getJobs() != null || req.getOptions() != null) {
                    optionRepository.deleteByFormVersionId(savedDraft.getId());
                    jobRepository.deleteByFormVersionId(savedDraft.getId());
                    saveJobsAndOptionsForVersion(savedDraft, req.getJobs(), req.getOptions());
                }
            }
        }

        ObjectNode saveMeta = objectMapper.createObjectNode();
        if (didPublish && publishedVersionNum != null) {
            saveMeta.put("version", publishedVersionNum);
            trackingService.recordAdminEvent(orgId, form.getId(), trackedVersion != null ? trackedVersion.getId() : null,
                    "form.published", "FORM", form.getId().toString(), null, null, saveMeta);
        } else if (wasActive && !Boolean.TRUE.equals(form.getIsActive())) {
            trackingService.recordAdminEvent(orgId, form.getId(), trackedVersion != null ? trackedVersion.getId() : null,
                    "form.archived", "FORM", form.getId().toString(), null, null, saveMeta);
        } else {
            saveMeta.put("autosave", Boolean.TRUE.equals(req.getAutosave()));
            trackingService.recordAdminEvent(orgId, form.getId(), trackedVersion != null ? trackedVersion.getId() : null,
                    "form.draft_saved", "FORM", form.getId().toString(), null, null, saveMeta);
        }

        return getAdminFormDetail(orgId, formId);
    }

    private Map<UUID, RegistrationSubOperation> clonePayStructureFromVersion(
            RegistrationFormVersion sourceVersion,
            RegistrationFormVersion targetVersion) {
        if (sourceVersion == null || targetVersion == null || sourceVersion.getId().equals(targetVersion.getId())) {
            return Map.of();
        }
        Map<UUID, RegistrationSubOperation> subOpByOldId = new HashMap<>();
        List<RegistrationSubOperation> sourceSubOps = subOperationRepository
                .findByFormVersionIdOrderBySortOrderAsc(sourceVersion.getId());
        for (RegistrationSubOperation src : sourceSubOps) {
            RegistrationSubOperation copy = subOperationRepository.save(RegistrationSubOperation.builder()
                    .formVersion(targetVersion)
                    .name(src.getName())
                    .description(src.getDescription())
                    .isDefault(src.getIsDefault())
                    .sortOrder(src.getSortOrder())
                    .payStructureType(src.getPayStructureType())
                    .flatFeeCents(src.getFlatFeeCents())
                    .perEventFeeCents(src.getPerEventFeeCents())
                    .firstEventFeeCents(src.getFirstEventFeeCents())
                    .additionalEventFeeCents(src.getAdditionalEventFeeCents())
                    .build());
            subOpByOldId.put(src.getId(), copy);
        }

        List<RegistrationFee> sourceFees = feeRepository.findByFormVersionIdOrderBySortOrderAsc(sourceVersion.getId());
        for (RegistrationFee src : sourceFees) {
            RegistrationSubOperation mappedSubOp = src.getSubOperation() != null
                    ? subOpByOldId.get(src.getSubOperation().getId())
                    : null;
            feeRepository.save(RegistrationFee.builder()
                    .formVersion(targetVersion)
                    .subOperation(mappedSubOp)
                    .name(src.getName())
                    .description(src.getDescription())
                    .feeType(src.getFeeType())
                    .amountCents(src.getAmountCents())
                    .percentageBps(src.getPercentageBps())
                    .applyScope(src.getApplyScope())
                    .isActive(src.getIsActive())
                    .sortOrder(src.getSortOrder())
                    .build());
        }

        List<RegistrationMerchandise> sourceMerch = merchandiseRepository
                .findByFormVersionIdOrderBySortOrderAsc(sourceVersion.getId());
        for (RegistrationMerchandise src : sourceMerch) {
            RegistrationSubOperation mappedSubOp = src.getSubOperation() != null
                    ? subOpByOldId.get(src.getSubOperation().getId())
                    : null;
            merchandiseRepository.save(RegistrationMerchandise.builder()
                    .formVersion(targetVersion)
                    .subOperation(mappedSubOp)
                    .name(src.getName())
                    .description(src.getDescription())
                    .priceCents(src.getPriceCents())
                    .imageUrl(src.getImageUrl())
                    .variantsJson(src.getVariantsJson())
                    .maxQuantityPerOrder(src.getMaxQuantityPerOrder())
                    .isTaxable(src.getIsTaxable())
                    .isActive(src.getIsActive())
                    .sortOrder(src.getSortOrder())
                    .build());
        }

        taxConfigRepository.findByFormVersionId(sourceVersion.getId()).ifPresent(srcTax ->
                taxConfigRepository.save(RegistrationTaxConfig.builder()
                        .formVersion(targetVersion)
                        .eventsTaxEnabled(srcTax.getEventsTaxEnabled())
                        .eventsTaxBps(srcTax.getEventsTaxBps())
                        .eventsTaxLabel(srcTax.getEventsTaxLabel())
                        .merchTaxEnabled(srcTax.getMerchTaxEnabled())
                        .merchTaxBps(srcTax.getMerchTaxBps())
                        .merchTaxLabel(srcTax.getMerchTaxLabel())
                        .build()));

        return subOpByOldId;
    }

    private void saveJobsAndOptionsForVersion(
            RegistrationFormVersion version,
            List<AdminJobCreateRequestDto> jobDtos,
            List<AdminOptionCreateRequestDto> optionDtos) {
        saveJobsAndOptionsForVersion(version, jobDtos, optionDtos, Map.of());
    }

    private void saveJobsAndOptionsForVersion(
            RegistrationFormVersion version,
            List<AdminJobCreateRequestDto> jobDtos,
            List<AdminOptionCreateRequestDto> optionDtos,
            Map<UUID, RegistrationSubOperation> subOpOverrides) {
        FormMode formMode = version.getForm() != null ? version.getForm().getFormMode() : null;
        boolean isTournamentMode = formMode == FormMode.COMPETITION_CATEGORIES;
        TournamentRankLadder tournamentLadder = isTournamentMode
                ? buildTournamentRankLadder(version.getForm().getRanksJson(), version.getForm().getRankCategoriesJson())
                : null;
        boolean enforceTournamentRanks = isTournamentMode && tournamentLadder != null
                && (!tournamentLadder.orderedRanks().isEmpty() || !tournamentLadder.orderedCategories().isEmpty());
        Map<UUID, RegistrationJob> jobByInputId = new HashMap<>();
        List<RegistrationOption> optionsToSave = new ArrayList<>();

        if (jobDtos != null && !jobDtos.isEmpty()) {
            for (int i = 0; i < jobDtos.size(); i++) {
                AdminJobCreateRequestDto jobDto = jobDtos.get(i);
                if (jobDto.getMinAge() != null && jobDto.getMaxAge() != null && jobDto.getMinAge() > jobDto.getMaxAge()) {
                    throw new IllegalArgumentException(
                            "Job '" + jobDto.getTitle() + "' minAge cannot be greater than maxAge");
                }
                String rankSelectionMode = "CATEGORIES";
                List<RankCategoryDto> normalizedCategories;
                List<String> normalizedRanks;
                List<String> normalizedRankClasses;
                if (enforceTournamentRanks) {
                    String rawMode = jobDto.getRankSelectionMode();
                    rankSelectionMode = (rawMode == null || rawMode.isBlank())
                            ? "CATEGORIES"
                            : rawMode.trim().toUpperCase(Locale.ROOT);
                    if (!"CATEGORIES".equals(rankSelectionMode) && !"RANKS".equals(rankSelectionMode)) {
                        throw new IllegalArgumentException(
                                "Event '" + jobDto.getTitle() + "' has invalid rankSelectionMode '" + rawMode
                                        + "'. Must be CATEGORIES or RANKS.");
                    }
                    if ("CATEGORIES".equals(rankSelectionMode)) {
                        Map<String, RankCategoryDto> overrideByLower = new LinkedHashMap<>();
                        List<String> selectedCategoryNames = new ArrayList<>();
                        if (jobDto.getRankClasses() != null) {
                            for (String catName : jobDto.getRankClasses()) {
                                if (catName != null && !catName.isBlank()) {
                                    selectedCategoryNames.add(catName.trim());
                                }
                            }
                        }
                        if (jobDto.getRankCategories() != null) {
                            for (RankCategoryDto cat : jobDto.getRankCategories()) {
                                if (cat == null || cat.getName() == null || cat.getName().isBlank()) {
                                    throw new IllegalArgumentException(
                                            "Event '" + jobDto.getTitle() + "' contains a rank category with an empty name.");
                                }
                                String trimmedName = cat.getName().trim();
                                String key = trimmedName.toLowerCase(Locale.ROOT);
                                if (!tournamentLadder.categoryByLower().containsKey(key)) {
                                    throw new IllegalArgumentException(
                                            "Event '" + jobDto.getTitle() + "' references unknown rank category '" + trimmedName + "'.");
                                }
                                overrideByLower.put(key, cat);
                                selectedCategoryNames.add(trimmedName);
                            }
                        }
                        if (selectedCategoryNames.isEmpty()) {
                            throw new IllegalArgumentException(
                                    "Event '" + jobDto.getTitle() + "' must select at least one rank category.");
                        }
                        Set<String> selectedLower = new LinkedHashSet<>();
                        for (String catName : selectedCategoryNames) {
                            String key = catName.toLowerCase(Locale.ROOT);
                            if (!tournamentLadder.categoryByLower().containsKey(key)) {
                                throw new IllegalArgumentException(
                                        "Event '" + jobDto.getTitle() + "' references unknown rank category '" + catName + "'.");
                            }
                            selectedLower.add(key);
                        }

                        List<RankCategoryDto> resolvedCategories = new ArrayList<>();
                        Set<String> eventRanksLower = new LinkedHashSet<>();
                        for (RankCategoryDto tournamentCat : tournamentLadder.orderedCategories()) {
                            String catKey = tournamentCat.getName().toLowerCase(Locale.ROOT);
                            if (!selectedLower.contains(catKey)) {
                                continue;
                            }
                            RankCategoryDto override = overrideByLower.get(catKey);
                            List<String> resolvedCatRanks;
                            if (override != null && override.getRanks() != null) {
                                if (override.getRanks().isEmpty()) {
                                    throw new IllegalArgumentException(
                                            "Event '" + jobDto.getTitle() + "' rank category '" + tournamentCat.getName()
                                                    + "' must include at least one rank.");
                                }
                                Set<String> catRanksLower = new LinkedHashSet<>();
                                for (String r : override.getRanks()) {
                                    if (r == null || r.isBlank()) {
                                        throw new IllegalArgumentException(
                                                "Event '" + jobDto.getTitle() + "' rank category '" + tournamentCat.getName()
                                                        + "' contains an empty rank name.");
                                    }
                                    String rKey = r.trim().toLowerCase(Locale.ROOT);
                                    if (!tournamentLadder.rankIndexByLower().containsKey(rKey)) {
                                        throw new IllegalArgumentException(
                                                "Event '" + jobDto.getTitle() + "' references unknown rank '" + r + "'.");
                                    }
                                    catRanksLower.add(rKey);
                                }
                                resolvedCatRanks = tournamentLadder.orderedRanks().stream()
                                        .filter(r -> catRanksLower.contains(r.toLowerCase(Locale.ROOT)))
                                        .toList();
                            } else {
                                resolvedCatRanks = tournamentCat.getRanks();
                            }
                            if (resolvedCatRanks.isEmpty()) {
                                throw new IllegalArgumentException(
                                        "Event '" + jobDto.getTitle() + "' rank category '" + tournamentCat.getName()
                                                + "' must include at least one rank.");
                            }
                            for (String r : resolvedCatRanks) {
                                eventRanksLower.add(r.toLowerCase(Locale.ROOT));
                            }
                            resolvedCategories.add(RankCategoryDto.builder()
                                    .name(tournamentCat.getName())
                                    .ranks(resolvedCatRanks)
                                    .build());
                        }
                        normalizedCategories = List.copyOf(resolvedCategories);
                        normalizedRankClasses = normalizedCategories.stream()
                                .map(RankCategoryDto::getName)
                                .toList();
                        normalizedRanks = tournamentLadder.orderedRanks().stream()
                                .filter(r -> eventRanksLower.contains(r.toLowerCase(Locale.ROOT)))
                                .toList();
                    } else {
                        List<String> selectedRanks = normalizeStringList(jobDto.getRanks());
                        if (selectedRanks.isEmpty()) {
                            throw new IllegalArgumentException(
                                    "Event '" + jobDto.getTitle() + "' must select at least one rank.");
                        }
                        Set<String> selectedRanksLower = new LinkedHashSet<>();
                        for (String r : selectedRanks) {
                            String key = r.toLowerCase(Locale.ROOT);
                            if (!tournamentLadder.rankIndexByLower().containsKey(key)) {
                                throw new IllegalArgumentException(
                                        "Event '" + jobDto.getTitle() + "' references unknown rank '" + r + "'.");
                            }
                            selectedRanksLower.add(key);
                        }
                        List<RankCategoryDto> grouped = new ArrayList<>();
                        for (RankCategoryDto cat : tournamentLadder.orderedCategories()) {
                            List<String> matchingRanks = cat.getRanks().stream()
                                    .filter(r -> selectedRanksLower.contains(r.toLowerCase(Locale.ROOT)))
                                    .toList();
                            if (!matchingRanks.isEmpty()) {
                                grouped.add(RankCategoryDto.builder()
                                        .name(cat.getName())
                                        .ranks(matchingRanks)
                                        .build());
                            }
                        }
                        normalizedCategories = List.copyOf(grouped);
                        normalizedRankClasses = List.of();
                        normalizedRanks = tournamentLadder.orderedRanks().stream()
                                .filter(r -> selectedRanksLower.contains(r.toLowerCase(Locale.ROOT)))
                                .toList();
                    }
                } else {
                    normalizedCategories = normalizeRankCategories(jobDto.getRankCategories());
                    if (!normalizedCategories.isEmpty()) {
                        normalizedRankClasses = normalizedCategories.stream()
                                .map(RankCategoryDto::getName)
                                .toList();
                        normalizedRanks = normalizedCategories.stream()
                                .flatMap(c -> c.getRanks().stream())
                                .distinct()
                                .toList();
                    } else {
                        normalizedRanks = normalizeStringList(jobDto.getRanks());
                        normalizedRankClasses = normalizeStringList(jobDto.getRankClasses());
                    }
                }
                RegistrationSubOperation jobSubOp = resolveSubOpForVersion(jobDto.getSubOperationId(), subOpOverrides);
                String resolvedJobRef = jobDto.getExternalJobRef() != null && !jobDto.getExternalJobRef().isBlank()
                        ? jobDto.getExternalJobRef().trim()
                        : (jobDto.getId() != null
                                ? jobRepository.findById(jobDto.getId())
                                        .map(RegistrationJob::getExternalJobRef)
                                        .filter(ref -> ref != null && !ref.isBlank())
                                        .orElseGet(() -> UUID.randomUUID().toString())
                                : UUID.randomUUID().toString());
                RegistrationJob savedJob = jobRepository.save(RegistrationJob.builder()
                        .formVersion(version)
                        .subOperation(jobSubOp)
                        .title(jobDto.getTitle().trim())
                        .description(jobDto.getDescription())
                        .location(jobDto.getLocation())
                        .requirements(jobDto.getRequirements())
                        .sortOrder(jobDto.getSortOrder() != null ? jobDto.getSortOrder() : i)
                        .externalJobRef(resolvedJobRef)
                        .minAge(jobDto.getMinAge())
                        .maxAge(jobDto.getMaxAge())
                        .rankSelectionMode(rankSelectionMode)
                        .ranksJson(objectMapper.valueToTree(normalizedRanks))
                        .rankClassesJson(objectMapper.valueToTree(normalizedRankClasses))
                        .rankCategoriesJson(objectMapper.valueToTree(normalizedCategories))
                        .build());
                if (jobDto.getId() != null) {
                    jobByInputId.put(jobDto.getId(), savedJob);
                }
                if (jobDto.getShifts() != null && !jobDto.getShifts().isEmpty()) {
                    for (int j = 0; j < jobDto.getShifts().size(); j++) {
                        AdminOptionCreateRequestDto childDto = jobDto.getShifts().get(j);
                        if (enforceTournamentRanks) {
                            validateDivisionAgainstEvent(
                                    jobDto.getTitle(),
                                    rankSelectionMode,
                                    normalizedCategories,
                                    normalizedRanks,
                                    tournamentLadder,
                                    childDto);
                        }
                        optionsToSave.add(buildOptionEntity(version, savedJob, childDto, j, subOpOverrides));
                    }
                }
            }
        }

        if (optionDtos != null && !optionDtos.isEmpty()) {
            for (int i = 0; i < optionDtos.size(); i++) {
                AdminOptionCreateRequestDto optDto = optionDtos.get(i);
                RegistrationJob linkedJob = optDto.getJobId() != null ? jobByInputId.get(optDto.getJobId()) : null;
                optionsToSave.add(buildOptionEntity(version, linkedJob, optDto, i, subOpOverrides));
            }
        }

        if (!optionsToSave.isEmpty()) {
            optionRepository.saveAll(optionsToSave);
        }
    }

    private RegistrationSubOperation resolveSubOpForVersion(
            UUID requestedSubOpId,
            Map<UUID, RegistrationSubOperation> subOpOverrides) {
        if (requestedSubOpId == null) {
            return null;
        }
        if (subOpOverrides != null && subOpOverrides.containsKey(requestedSubOpId)) {
            return subOpOverrides.get(requestedSubOpId);
        }
        return subOperationRepository.findById(requestedSubOpId).orElse(null);
    }

    private RegistrationOption buildOptionEntity(
            RegistrationFormVersion version,
            RegistrationJob job,
            AdminOptionCreateRequestDto optDto,
            int defaultSortOrder,
            Map<UUID, RegistrationSubOperation> subOpOverrides) {
        ObjectNode meta = (optDto.getMetadataJson() != null && optDto.getMetadataJson().isObject())
                ? (ObjectNode) optDto.getMetadataJson().deepCopy()
                : objectMapper.createObjectNode();
        if (optDto.getStartTime() != null && !optDto.getStartTime().isBlank()) {
            meta.put("startTime", optDto.getStartTime().trim());
        }
        if (optDto.getEndTime() != null && !optDto.getEndTime().isBlank()) {
            meta.put("endTime", optDto.getEndTime().trim());
        }
        if (optDto.getShiftName() != null && !optDto.getShiftName().isBlank()) {
            meta.put("shiftName", optDto.getShiftName().trim());
        }
        if (optDto.getLocation() != null && !optDto.getLocation().isBlank()) {
            meta.put("location", optDto.getLocation().trim());
        }
        if (optDto.getRequirements() != null && !optDto.getRequirements().isBlank()) {
            meta.put("requirements", optDto.getRequirements().trim());
        }
        if (optDto.getFeeCents() != null) {
            meta.put("feeCents", optDto.getFeeCents());
        }

        RegistrationSubOperation optSubOp = optDto.getSubOperationId() != null
                ? resolveSubOpForVersion(optDto.getSubOperationId(), subOpOverrides)
                : (job != null ? job.getSubOperation() : null);

        return RegistrationOption.builder()
                .formVersion(version)
                .job(job)
                .subOperation(optSubOp)
                .externalRefId(optDto.getExternalRefId())
                .optionType(optDto.getOptionType())
                .label(optDto.getLabel())
                .metadataJson(meta)
                .visibleToRolesJson(optDto.getVisibleToRoles() != null
                        ? objectMapper.valueToTree(optDto.getVisibleToRoles())
                        : objectMapper.createArrayNode())
                .maxCapacity(optDto.getMaxCapacity())
                .reservedCount(0)
                .sortOrder(optDto.getSortOrder() != null ? optDto.getSortOrder() : defaultSortOrder)
                .build();
    }

    private void validateRoleAssignments(JsonNode schemaJson) {
        if (schemaJson == null || !schemaJson.isObject()) {
            return;
        }
        JsonNode fieldsNode = schemaJson.get("fields");
        if (fieldsNode == null || !fieldsNode.isArray()) {
            return;
        }
        for (JsonNode field : fieldsNode) {
            JsonNode roleAssignments = field.get("roleAssignments");
            if (hasNonEmptyRoleAssignments(roleAssignments)) {
                String type = field.path("type").asText("").trim().toLowerCase(Locale.ROOT);
                if (!CHOICE_FIELD_TYPES.contains(type)) {
                    throw new IllegalArgumentException("Role assignments are only allowed on non-free-text choice questions");
                }
            }
            JsonNode ageRoleAssignments = field.get("ageRoleAssignments");
            if (ageRoleAssignments != null && !ageRoleAssignments.isNull()) {
                if (!ageRoleAssignments.isArray()) {
                    throw new IllegalArgumentException("ageRoleAssignments must be an array");
                }
                if (!ageRoleAssignments.isEmpty()) {
                    if (!isDobField(field)) {
                        throw new IllegalArgumentException("Age-based role assignments are only allowed on Date of Birth fields");
                    }
                    for (JsonNode rule : ageRoleAssignments) {
                        validateAgeRoleRule(rule);
                    }
                }
            }
        }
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

    private void validateAgeRoleRule(JsonNode rule) {
        if (rule == null || !rule.isObject()) {
            throw new IllegalArgumentException("Each ageRoleAssignments entry must be an object");
        }
        String rawOp = rule.path("operator").asText("").trim();
        String op = switch (rawOp.toLowerCase(Locale.ROOT)) {
            case "gt", ">" -> "gt";
            case "lt", "<" -> "lt";
            case "eq", "=" -> "eq";
            case "gte", ">=" -> "gte";
            case "lte", "<=" -> "lte";
            case "between" -> "between";
            default -> null;
        };
        if (op == null) {
            throw new IllegalArgumentException("Invalid ageRoleAssignments operator: " + rawOp);
        }
        if ("between".equals(op)) {
            if (!rule.hasNonNull("minAge") || !rule.get("minAge").isIntegralNumber()
                    || !rule.hasNonNull("maxAge") || !rule.get("maxAge").isIntegralNumber()) {
                throw new IllegalArgumentException("minAge and maxAge integers are required for 'between' operator");
            }
            int minAge = rule.get("minAge").asInt();
            int maxAge = rule.get("maxAge").asInt();
            if (minAge < 0 || maxAge < 0 || minAge > maxAge) {
                throw new IllegalArgumentException("ageRoleAssignments 'between' requires 0 <= minAge <= maxAge");
            }
        } else {
            if (!rule.hasNonNull("age") || !rule.get("age").isIntegralNumber()) {
                throw new IllegalArgumentException("Integer 'age' is required for operator: " + op);
            }
            int age = rule.get("age").asInt();
            if (age < 0) {
                throw new IllegalArgumentException("ageRoleAssignments 'age' must be >= 0");
            }
        }
    }

    private boolean hasNonEmptyRoleAssignments(JsonNode roleAssignments) {
        if (roleAssignments == null || roleAssignments.isNull()) {
            return false;
        }
        if (roleAssignments.isObject()) {
            for (Map.Entry<String, JsonNode> entry : roleAssignments.properties()) {
                JsonNode val = entry.getValue();
                if (val != null && val.isArray() && !val.isEmpty()) {
                    return true;
                }
                if (val != null && val.isTextual() && !val.asText().isBlank()) {
                    return true;
                }
            }
            return false;
        }
        if (roleAssignments.isArray()) {
            return !roleAssignments.isEmpty();
        }
        return false;
    }

    private Set<String> extractDerivableRoleCodes(JsonNode schemaJson) {
        if (schemaJson == null || !schemaJson.isObject()) {
            return Set.of();
        }
        JsonNode fieldsNode = schemaJson.get("fields");
        if (fieldsNode == null || !fieldsNode.isArray()) {
            return Set.of();
        }
        Set<String> codes = new LinkedHashSet<>();
        for (JsonNode field : fieldsNode) {
            if ("ADMIN_ONLY".equalsIgnoreCase(field.path("visibility").asText("PUBLIC"))) {
                continue;
            }
            String type = field.path("type").asText("").trim().toLowerCase(Locale.ROOT);
            JsonNode roleAssignments = field.get("roleAssignments");
            if (CHOICE_FIELD_TYPES.contains(type) && roleAssignments != null && !roleAssignments.isNull()) {
                if (roleAssignments.isObject()) {
                    for (Map.Entry<String, JsonNode> entry : roleAssignments.properties()) {
                        collectRoleCodes(entry.getValue(), codes);
                    }
                } else if (roleAssignments.isArray()) {
                    for (JsonNode entry : roleAssignments) {
                        collectRoleCodes(entry.get("roleCodes"), codes);
                    }
                }
            }
            JsonNode ageRoleAssignments = field.get("ageRoleAssignments");
            if (isDobField(field) && ageRoleAssignments != null && ageRoleAssignments.isArray()) {
                for (JsonNode rule : ageRoleAssignments) {
                    collectRoleCodes(rule.get("roleCodes"), codes);
                }
            }
        }
        return codes;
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

    private List<PublicJobDto> buildPublicJobs(
            List<RegistrationJob> jobs,
            List<RegistrationOption> visibleOptions,
            boolean includeEmptyJobs) {
        if (jobs == null || jobs.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<PublicOptionDto>> shiftsByJobId = new LinkedHashMap<>();
        for (RegistrationOption opt : visibleOptions) {
            if (opt.getJob() != null) {
                shiftsByJobId
                        .computeIfAbsent(opt.getJob().getId(), k -> new ArrayList<>())
                        .add(toPublicOptionDto(opt));
            }
        }
        List<PublicJobDto> result = new ArrayList<>();
        for (RegistrationJob job : jobs) {
            List<PublicOptionDto> shifts = shiftsByJobId.getOrDefault(job.getId(), List.of());
            if (!includeEmptyJobs && shifts.isEmpty()) {
                continue;
            }
            result.add(PublicJobDto.builder()
                    .subOperationId(job.getSubOperation() != null ? job.getSubOperation().getId() : null)
                    .title(job.getTitle())
                    .description(job.getDescription())
                    .location(job.getLocation())
                    .requirements(job.getRequirements())
                    .sortOrder(job.getSortOrder())
                    .minAge(job.getMinAge())
                    .maxAge(job.getMaxAge())
                    .rankSelectionMode(job.getRankSelectionMode() != null ? job.getRankSelectionMode() : "CATEGORIES")
                    .ranks(extractStringList(job.getRanksJson()))
                    .rankClasses(extractStringList(job.getRankClassesJson()))
                    .rankCategories(extractRankCategories(job.getRankCategoriesJson()))
                    .shifts(shifts)
                    .build());
        }
        return result;
    }

    private PublicOptionDto toPublicOptionDto(RegistrationOption opt) {
        RegistrationJob job = opt.getJob();
        JsonNode meta = opt.getMetadataJson();
        String jobTitle = job != null ? job.getTitle() : textOrNull(meta, "jobTitle");
        String jobDescription = job != null ? job.getDescription() : textOrNull(meta, "jobDescription");
        String location = job != null && job.getLocation() != null ? job.getLocation() : textOrNull(meta, "location");
        String requirements = job != null && job.getRequirements() != null ? job.getRequirements() : textOrNull(meta, "requirements");
        String startTime = firstNonBlank(textOrNull(meta, "startTime"), textOrNull(meta, "start_time"));
        String endTime = firstNonBlank(textOrNull(meta, "endTime"), textOrNull(meta, "end_time"));
        Integer feeCents = intOrNull(meta, "feeCents", "fee_cents");
        Integer minAge = intOrNull(meta, "minAge", "min_age");
        Integer maxAge = intOrNull(meta, "maxAge", "max_age");
        Integer spotsRemaining = opt.getMaxCapacity() != null
                ? Math.max(0, opt.getMaxCapacity() - opt.getReservedCount())
                : null;

        return PublicOptionDto.builder()
                .id(opt.getId())
                .subOperationId(opt.getSubOperation() != null ? opt.getSubOperation().getId() : null)
                .optionType(opt.getOptionType())
                .label(opt.getLabel())
                .jobTitle(jobTitle)
                .jobDescription(jobDescription)
                .shiftName(opt.getLabel())
                .startTime(startTime)
                .endTime(endTime)
                .location(location)
                .requirements(requirements)
                .feeCents(feeCents)
                .sortOrder(opt.getSortOrder())
                .metadataJson(meta)
                .visibleToRoles(registrationRoleService.extractVisibleToRoles(opt.getVisibleToRolesJson()))
                .maxCapacity(opt.getMaxCapacity())
                .reservedCount(opt.getReservedCount())
                .spotsRemaining(spotsRemaining)
                .minAge(minAge)
                .maxAge(maxAge)
                .build();
    }

    private List<String> normalizeStringList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                seen.add(item.trim());
            }
        }
        return List.copyOf(seen);
    }

    private List<String> extractStringList(JsonNode node) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode item : node) {
            if (item != null && item.isString() && !item.asString().isBlank()) {
                out.add(item.asString().trim());
            }
        }
        return out;
    }

    private List<RankCategoryDto> normalizeRankCategories(List<RankCategoryDto> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Map<String, RankCategoryDto> byLowerName = new LinkedHashMap<>();
        for (RankCategoryDto cat : raw) {
            if (cat == null || cat.getName() == null || cat.getName().isBlank()) {
                continue;
            }
            String trimmedName = cat.getName().trim();
            String key = trimmedName.toLowerCase(Locale.ROOT);
            List<String> childRanks = normalizeStringList(cat.getRanks());
            RankCategoryDto existing = byLowerName.get(key);
            if (existing == null) {
                byLowerName.put(key, RankCategoryDto.builder()
                        .name(trimmedName)
                        .ranks(new ArrayList<>(childRanks))
                        .build());
            } else {
                Set<String> seen = existing.getRanks().stream()
                        .map(r -> r.toLowerCase(Locale.ROOT))
                        .collect(Collectors.toSet());
                for (String r : childRanks) {
                    if (seen.add(r.toLowerCase(Locale.ROOT))) {
                        existing.getRanks().add(r);
                    }
                }
            }
        }
        return List.copyOf(byLowerName.values());
    }

    private List<RankCategoryDto> extractRankCategories(JsonNode node) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            return List.of();
        }
        List<RankCategoryDto> out = new ArrayList<>();
        for (JsonNode item : node) {
            if (item == null || !item.isObject()) continue;
            String name = textOrNull(item, "name");
            if (name == null) continue;
            List<String> ranks = extractStringList(item.get("ranks"));
            out.add(RankCategoryDto.builder().name(name).ranks(ranks).build());
        }
        return out;
    }

    private List<String> normalizeStringListCaseInsensitive(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Map<String, String> byLower = new LinkedHashMap<>();
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                String trimmed = item.trim();
                byLower.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
            }
        }
        return List.copyOf(byLower.values());
    }

    private List<String> validateAndNormalizeTournamentRanks(List<String> rawRanks, List<RankCategoryDto> fallbackCategories) {
        Map<String, String> byLower = new LinkedHashMap<>();
        if (rawRanks != null && !rawRanks.isEmpty()) {
            for (String rank : rawRanks) {
                if (rank == null || rank.isBlank()) {
                    throw new IllegalArgumentException("Tournament rank cannot be empty.");
                }
                String trimmed = rank.trim();
                byLower.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
            }
        } else if (fallbackCategories != null && !fallbackCategories.isEmpty()) {
            for (RankCategoryDto cat : fallbackCategories) {
                if (cat == null || cat.getRanks() == null) {
                    continue;
                }
                for (String rank : cat.getRanks()) {
                    if (rank != null && !rank.isBlank()) {
                        String trimmed = rank.trim();
                        byLower.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
                    }
                }
            }
        }
        if (byLower.isEmpty()) {
            return List.of();
        }
        return List.copyOf(byLower.values());
    }

    private List<RankCategoryDto> validateAndNormalizeTournamentRankCategories(
            List<RankCategoryDto> raw,
            List<String> tournamentRanks) {
        if (raw == null || raw.isEmpty()) {
            if (tournamentRanks == null || tournamentRanks.isEmpty()) {
                return List.of();
            }
            throw new IllegalArgumentException(
                    "Tournament must include at least one rank category with at least one rank.");
        }
        Map<String, String> canonicalRankByLower = new LinkedHashMap<>();
        for (String r : tournamentRanks) {
            canonicalRankByLower.putIfAbsent(r.toLowerCase(Locale.ROOT), r);
        }

        List<RankCategoryDto> normalized = new ArrayList<>();
        Set<String> seenCategoryNames = new LinkedHashSet<>();

        for (RankCategoryDto cat : raw) {
            if (cat == null || cat.getName() == null || cat.getName().isBlank()) {
                throw new IllegalArgumentException("Every tournament rank category must have a non-empty name.");
            }
            String trimmedName = cat.getName().trim();
            String catKey = trimmedName.toLowerCase(Locale.ROOT);
            if (!seenCategoryNames.add(catKey)) {
                throw new IllegalArgumentException(
                        "Duplicate tournament rank category name: '" + trimmedName + "'.");
            }
            List<String> rawRanks = cat.getRanks();
            if (rawRanks == null || rawRanks.isEmpty()) {
                throw new IllegalArgumentException(
                        "Tournament rank category '" + trimmedName + "' must include at least one rank.");
            }
            Map<String, String> categoryRanksByLower = new LinkedHashMap<>();
            for (String rank : rawRanks) {
                if (rank == null || rank.isBlank()) {
                    throw new IllegalArgumentException(
                            "Tournament rank category '" + trimmedName + "' contains an empty rank name.");
                }
                String trimmedRank = rank.trim();
                String rankKey = trimmedRank.toLowerCase(Locale.ROOT);
                String canonicalRank = canonicalRankByLower.get(rankKey);
                if (canonicalRank == null) {
                    throw new IllegalArgumentException(
                            "Tournament rank category '" + trimmedName + "' references unknown rank '" + trimmedRank
                                    + "' not present in tournament ranks.");
                }
                categoryRanksByLower.putIfAbsent(rankKey, canonicalRank);
            }
            normalized.add(RankCategoryDto.builder()
                    .name(trimmedName)
                    .ranks(List.copyOf(categoryRanksByLower.values()))
                    .build());
        }
        return List.copyOf(normalized);
    }

    private TournamentRankLadder buildTournamentRankLadder(List<String> rawRanks, List<RankCategoryDto> rawCategories) {
        List<String> orderedRanks = validateAndNormalizeTournamentRanks(rawRanks, rawCategories);
        List<RankCategoryDto> orderedCategories = validateAndNormalizeTournamentRankCategories(rawCategories, orderedRanks);
        Map<String, Integer> categoryIndexByLower = new LinkedHashMap<>();
        Map<String, RankCategoryDto> categoryByLower = new LinkedHashMap<>();
        Map<String, Integer> rankIndexByLower = new LinkedHashMap<>();
        for (int rankIdx = 0; rankIdx < orderedRanks.size(); rankIdx++) {
            rankIndexByLower.put(orderedRanks.get(rankIdx).toLowerCase(Locale.ROOT), rankIdx);
        }
        for (int catIdx = 0; catIdx < orderedCategories.size(); catIdx++) {
            RankCategoryDto cat = orderedCategories.get(catIdx);
            String catKey = cat.getName().toLowerCase(Locale.ROOT);
            categoryIndexByLower.put(catKey, catIdx);
            categoryByLower.put(catKey, cat);
        }
        return new TournamentRankLadder(orderedRanks, orderedCategories, categoryIndexByLower, categoryByLower, rankIndexByLower);
    }

    private record TournamentRankLadder(
            List<String> orderedRanks,
            List<RankCategoryDto> orderedCategories,
            Map<String, Integer> categoryIndexByLower,
            Map<String, RankCategoryDto> categoryByLower,
            Map<String, Integer> rankIndexByLower
    ) {}

    private void validateDivisionAgainstEvent(
            String eventTitle,
            String rankSelectionMode,
            List<RankCategoryDto> eventCategories,
            List<String> eventRanks,
            TournamentRankLadder tournamentLadder,
            AdminOptionCreateRequestDto divisionDto) {
        JsonNode meta = divisionDto.getMetadataJson();
        if (meta == null || !meta.isObject()) {
            return;
        }
        Integer minAge = intOrNull(meta, "minAge", "min_age");
        Integer maxAge = intOrNull(meta, "maxAge", "max_age");
        if (minAge != null && maxAge != null && minAge > maxAge) {
            throw new IllegalArgumentException(
                    "Division '" + divisionDto.getLabel() + "' minAge cannot be greater than maxAge.");
        }

        Double minWeight = doubleOrNull(meta, "minWeight", "min_weight");
        Double maxWeight = doubleOrNull(meta, "maxWeight", "max_weight");
        if ((minWeight != null && minWeight < 0) || (maxWeight != null && maxWeight < 0)) {
            throw new IllegalArgumentException(
                    "Division '" + divisionDto.getLabel() + "' weight cannot be negative.");
        }
        if (minWeight != null && maxWeight != null && minWeight > maxWeight) {
            throw new IllegalArgumentException(
                    "Division '" + divisionDto.getLabel() + "' minWeight cannot be greater than maxWeight.");
        }

        String rawRankMode = textOrNull(meta, "rankMode");
        String rankMode = rawRankMode != null ? rawRankMode.trim().toUpperCase(Locale.ROOT) : null;
        if (rankMode != null && !Set.of("NONE", "RANK_RANGE", "CATEGORY_RANGE").contains(rankMode)) {
            throw new IllegalArgumentException(
                    "Division '" + divisionDto.getLabel() + "' has invalid rankMode '" + rawRankMode + "'.");
        }

        String minRank = textOrNull(meta, "minRank");
        String maxRank = textOrNull(meta, "maxRank");
        String minRankCategory = textOrNull(meta, "minRankCategory");
        String maxRankCategory = textOrNull(meta, "maxRankCategory");

        boolean hasRankBounds = minRank != null || maxRank != null;
        boolean hasCategoryBounds = minRankCategory != null || maxRankCategory != null;

        if (hasRankBounds && hasCategoryBounds) {
            throw new IllegalArgumentException(
                    "Division '" + divisionDto.getLabel()
                            + "' cannot mix minRank/maxRank with minRankCategory/maxRankCategory.");
        }
        if ("NONE".equals(rankMode) && (hasRankBounds || hasCategoryBounds)) {
            throw new IllegalArgumentException(
                    "Division '" + divisionDto.getLabel()
                            + "' with rankMode NONE cannot specify rank or category bounds.");
        }
        if ("RANK_RANGE".equals(rankMode) && hasCategoryBounds) {
            throw new IllegalArgumentException(
                    "Division '" + divisionDto.getLabel()
                            + "' with rankMode RANK_RANGE cannot specify minRankCategory/maxRankCategory.");
        }
        if ("CATEGORY_RANGE".equals(rankMode) && hasRankBounds) {
            throw new IllegalArgumentException(
                    "Division '" + divisionDto.getLabel()
                            + "' with rankMode CATEGORY_RANGE cannot specify minRank/maxRank.");
        }
        if ("CATEGORY_RANGE".equals(rankMode) && !"CATEGORIES".equals(rankSelectionMode)) {
            throw new IllegalArgumentException(
                    "Division '" + divisionDto.getLabel()
                            + "' cannot use CATEGORY_RANGE when event '" + eventTitle + "' is in RANKS mode.");
        }

        if (hasRankBounds) {
            Set<String> allowedRanksLower = eventRanks.stream()
                    .map(r -> r.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet());
            if (minRank != null && !allowedRanksLower.contains(minRank.trim().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException(
                        "Division '" + divisionDto.getLabel() + "' minRank '" + minRank
                                + "' is not in event '" + eventTitle + "' eligible ranks.");
            }
            if (maxRank != null && !allowedRanksLower.contains(maxRank.trim().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException(
                        "Division '" + divisionDto.getLabel() + "' maxRank '" + maxRank
                                + "' is not in event '" + eventTitle + "' eligible ranks.");
            }
            if (minRank != null && maxRank != null) {
                int minIdx = tournamentLadder.rankIndexByLower().get(minRank.trim().toLowerCase(Locale.ROOT));
                int maxIdx = tournamentLadder.rankIndexByLower().get(maxRank.trim().toLowerCase(Locale.ROOT));
                if (minIdx > maxIdx) {
                    throw new IllegalArgumentException(
                            "Division '" + divisionDto.getLabel() + "' minRank '" + minRank
                                    + "' cannot be higher than maxRank '" + maxRank + "'.");
                }
            }
            return;
        }

        if (hasCategoryBounds) {
            if (!"CATEGORIES".equals(rankSelectionMode)) {
                throw new IllegalArgumentException(
                        "Division '" + divisionDto.getLabel()
                                + "' cannot use minRankCategory/maxRankCategory when event '" + eventTitle
                                + "' is in RANKS mode.");
            }
            Set<String> allowedCategoriesLower = eventCategories.stream()
                    .map(c -> c.getName().toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet());
            if (minRankCategory != null && !allowedCategoriesLower.contains(minRankCategory.trim().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException(
                        "Division '" + divisionDto.getLabel() + "' minRankCategory '" + minRankCategory
                                + "' is not in event '" + eventTitle + "' selected categories.");
            }
            if (maxRankCategory != null && !allowedCategoriesLower.contains(maxRankCategory.trim().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException(
                        "Division '" + divisionDto.getLabel() + "' maxRankCategory '" + maxRankCategory
                                + "' is not in event '" + eventTitle + "' selected categories.");
            }
            if (minRankCategory != null && maxRankCategory != null) {
                int minIdx = tournamentLadder.categoryIndexByLower().get(minRankCategory.trim().toLowerCase(Locale.ROOT));
                int maxIdx = tournamentLadder.categoryIndexByLower().get(maxRankCategory.trim().toLowerCase(Locale.ROOT));
                if (minIdx > maxIdx) {
                    throw new IllegalArgumentException(
                            "Division '" + divisionDto.getLabel() + "' minRankCategory '" + minRankCategory
                                    + "' cannot be higher than maxRankCategory '" + maxRankCategory + "'.");
                }
            }
            return;
        }

        Map<String, RankCategoryDto> categoryByLower = new LinkedHashMap<>();
        for (RankCategoryDto cat : eventCategories) {
            categoryByLower.put(cat.getName().toLowerCase(Locale.ROOT), cat);
        }

        String rankCategory = firstNonBlank(textOrNull(meta, "rankCategory"), textOrNull(meta, "rankClass"));
        RankCategoryDto matchedCategory = null;
        if (rankCategory != null) {
            matchedCategory = categoryByLower.get(rankCategory.toLowerCase(Locale.ROOT));
            if (matchedCategory == null) {
                throw new IllegalArgumentException(
                        "Division '" + divisionDto.getLabel() + "' rankCategory '" + rankCategory
                                + "' is not configured on event '" + eventTitle + "'.");
            }
        }

        List<String> selectedRanks = new ArrayList<>();
        if (meta.has("ranks") && meta.get("ranks").isArray()) {
            for (JsonNode rankNode : meta.get("ranks")) {
                String r = rankNode.asString("").trim();
                if (!r.isEmpty()) selectedRanks.add(r);
            }
        }
        String singleRank = textOrNull(meta, "rank");
        if (singleRank != null) {
            selectedRanks.add(singleRank);
        }

        if (!selectedRanks.isEmpty()) {
            if (matchedCategory == null) {
                throw new IllegalArgumentException(
                        "Division '" + divisionDto.getLabel()
                                + "' must select a rank category before selecting ranks.");
            }
            Set<String> allowedRanks = matchedCategory.getRanks().stream()
                    .map(r -> r.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet());
            for (String r : selectedRanks) {
                if (!allowedRanks.contains(r.toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException(
                            "Division '" + divisionDto.getLabel() + "' rank '" + r
                                    + "' does not belong to rank category '" + matchedCategory.getName() + "'.");
                }
            }
        }
    }

    private String textOrNull(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) return null;
        String val = node.get(field).asText(null);
        return (val != null && !val.isBlank()) ? val : null;
    }

    private String firstNonBlank(String a, String b) {
        return a != null ? a : b;
    }

    record DivisionAutoCriteria(boolean usesWeight, boolean usesHeight) {}

    static DivisionAutoCriteria resolveDivisionAutoCriteria(List<RegistrationOption> options) {
        return resolveAutoCriteria(options, null);
    }

    static DivisionAutoCriteria resolveAutoCriteria(List<RegistrationOption> options, JsonNode configJson) {
        boolean usesWeight = configBool(configJson, "requireWeight");
        boolean usesHeight = configBool(configJson, "requireHeight");
        if (options != null && (!usesWeight || !usesHeight)) {
            for (RegistrationOption opt : options) {
                JsonNode meta = opt != null ? opt.getMetadataJson() : null;
                if (meta == null || !meta.isObject()) continue;
                if (!usesWeight && (hasNonBlankMeta(meta, "minWeight")
                        || hasNonBlankMeta(meta, "maxWeight")
                        || hasNonBlankMeta(meta, "min_weight")
                        || hasNonBlankMeta(meta, "max_weight")
                        || hasNonBlankMeta(meta, "weight"))) {
                    usesWeight = true;
                }
                if (!usesHeight && (hasNonBlankMeta(meta, "height")
                        || hasNonBlankMeta(meta, "minHeight")
                        || hasNonBlankMeta(meta, "maxHeight"))) {
                    usesHeight = true;
                }
                if (usesWeight && usesHeight) break;
            }
        }
        return new DivisionAutoCriteria(usesWeight, usesHeight);
    }

    private static boolean configBool(JsonNode configJson, String key) {
        return configJson != null && configJson.isObject() && configJson.path(key).asBoolean(false);
    }

    private static boolean hasNonBlankMeta(JsonNode meta, String key) {
        if (!meta.hasNonNull(key)) return false;
        JsonNode node = meta.get(key);
        if (node.isNumber()) return true;
        return !node.asText("").trim().isEmpty();
    }

    static JsonNode withTournamentAutoFields(
            RegistrationForm form,
            List<RegistrationOption> options,
            JsonNode schemaJson,
            ObjectMapper objectMapper) {
        return withTournamentAutoFields(form, options, schemaJson, null, objectMapper);
    }

    static JsonNode withTournamentAutoFields(
            RegistrationForm form,
            List<RegistrationOption> options,
            JsonNode schemaJson,
            JsonNode configJson,
            ObjectMapper objectMapper) {
        if (form == null || form.getFormMode() != FormMode.COMPETITION_CATEGORIES) {
            return schemaJson;
        }
        List<String> ranks = resolveTournamentRanksList(form);
        DivisionAutoCriteria criteria = resolveAutoCriteria(options, configJson);
        if (ranks.isEmpty() && !criteria.usesWeight() && !criteria.usesHeight()) {
            return schemaJson;
        }
        ObjectNode root = (schemaJson != null && schemaJson.isObject())
                ? ((ObjectNode) schemaJson).deepCopy()
                : objectMapper.createObjectNode();
        ArrayNode fields = root.has("fields") && root.get("fields").isArray()
                ? (ArrayNode) root.get("fields")
                : root.putArray("fields");

        if (!ranks.isEmpty()) {
            boolean hasRankField = false;
            for (JsonNode field : fields) {
                String id = field.path("id").asText("").trim();
                String sysKey = field.path("systemKey").asText("").trim();
                String label = field.path("label").asText("").trim();
                if ("rank".equalsIgnoreCase(id) || "rank".equalsIgnoreCase(sysKey) || "rank".equalsIgnoreCase(label)) {
                    if (field.isObject()) {
                        ObjectNode obj = (ObjectNode) field;
                        obj.put("required", true);
                        ArrayNode opts = obj.putArray("options");
                        ranks.forEach(opts::add);
                    }
                    hasRankField = true;
                    break;
                }
            }
            if (!hasRankField) {
                ObjectNode rankField = objectMapper.createObjectNode();
                rankField.put("id", "rank");
                rankField.put("systemKey", "rank");
                rankField.put("type", "select");
                rankField.put("label", "Rank");
                rankField.put("required", true);
                ArrayNode opts = rankField.putArray("options");
                ranks.forEach(opts::add);
                fields.add(rankField);
            }
        }

        if (criteria.usesWeight()) {
            ensureSimpleAutoField(fields, objectMapper, "weight", "Weight", "number");
        }
        if (criteria.usesHeight()) {
            ensureSimpleAutoField(fields, objectMapper, "height", "Height", "text");
        }
        return root;
    }

    private static void ensureSimpleAutoField(
            ArrayNode fields,
            ObjectMapper objectMapper,
            String key,
            String label,
            String type) {
        for (JsonNode field : fields) {
            String id = field.path("id").asText("").trim();
            String sysKey = field.path("systemKey").asText("").trim();
            String fieldLabel = field.path("label").asText("").trim();
            if (key.equalsIgnoreCase(id) || key.equalsIgnoreCase(sysKey) || label.equalsIgnoreCase(fieldLabel)) {
                if (field.isObject()) {
                    ((ObjectNode) field).put("required", true);
                }
                return;
            }
        }
        ObjectNode node = objectMapper.createObjectNode();
        node.put("id", key);
        node.put("systemKey", key);
        node.put("type", type);
        node.put("label", label);
        node.put("required", true);
        fields.add(node);
    }

    static List<String> resolveTournamentRanksList(RegistrationForm form) {
        if (form.getRanksJson() != null && !form.getRanksJson().isEmpty()) {
            return form.getRanksJson().stream()
                    .filter(Objects::nonNull)
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
        }
        if (form.getRankCategoriesJson() != null && !form.getRankCategoriesJson().isEmpty()) {
            LinkedHashSet<String> deduped = new LinkedHashSet<>();
            for (RankCategoryDto cat : form.getRankCategoriesJson()) {
                if (cat == null || cat.getRanks() == null) continue;
                for (String r : cat.getRanks()) {
                    if (r != null && !r.trim().isEmpty()) {
                        deduped.add(r.trim());
                    }
                }
            }
            return List.copyOf(deduped);
        }
        return List.of();
    }

    private Integer intOrNull(JsonNode node, String... fields) {
        if (node == null) return null;
        for (String f : fields) {
            if (node.hasNonNull(f) && node.get(f).isNumber()) {
                return node.get(f).asInt();
            }
        }
        return null;
    }

    private Double doubleOrNull(JsonNode node, String... fields) {
        if (node == null) return null;
        for (String f : fields) {
            if (node.hasNonNull(f) && node.get(f).isNumber()) {
                return node.get(f).asDouble();
            }
        }
        return null;
    }

    @Transactional(readOnly = true)
    public List<RegistrationForm> listFormsByOrg(UUID orgId) {
        List<RegistrationForm> forms = formRepository.findByOrgIdOrderByCreatedAtUtcDesc(orgId);
        populateDashboardMetadata(forms);
        return forms;
    }

    @Transactional(readOnly = true)
    public List<RegistrationForm> listAllForms() {
        List<RegistrationForm> forms = formRepository.findAllByOrderByCreatedAtUtcDesc();
        populateDashboardMetadata(forms);
        return forms;
    }

    private void populateDashboardMetadata(List<RegistrationForm> forms) {
        for (RegistrationForm form : forms) {
            UUID formId = form.getId();
            if (formId == null) continue;
            Integer publishedVersion = versionRepository
                    .findTopByFormIdAndVersionGreaterThanOrderByVersionDesc(formId, 0)
                    .map(RegistrationFormVersion::getVersion)
                    .orElse(null);
            boolean hasDraft = versionRepository.findByFormIdAndVersion(formId, 0).isPresent();
            long submissionCount = submissionRepository.countByFormId(formId);
            form.setPublishedVersion(publishedVersion);
            form.setHasDraft(hasDraft);
            form.setSubmissionCount(submissionCount);
        }
    }

    @Transactional(readOnly = true)
    public PublicFormResponseDto getAdminFormDetail(UUID orgId, UUID formId) {
        RegistrationForm form = formRepository.findById(formId)
                .orElseThrow(() -> new EntityNotFoundException("Form not found: " + formId));
        if (!form.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Form belongs to another organization");
        }

        Integer publishedVersion = versionRepository.findTopByFormIdAndVersionGreaterThanOrderByVersionDesc(formId, 0)
                .map(RegistrationFormVersion::getVersion)
                .orElse(null);

        boolean hasDraft = versionRepository.findByFormIdAndVersion(formId, 0).isPresent();

        // Content source for admin builder: prefer draft version 0 if present, else published version
        RegistrationFormVersion contentVersion = versionRepository.findByFormIdAndVersion(formId, 0)
                .orElseGet(() -> versionRepository.findTopByFormIdOrderByVersionDesc(formId).orElse(null));

        List<RegistrationJob> allJobs = contentVersion == null ? List.of() : jobRepository.findByFormVersionIdOrderBySortOrderAsc(contentVersion.getId());
        List<RegistrationOption> allOptions = contentVersion == null ? List.of() : optionRepository.findByFormVersionIdOrderBySortOrderAsc(contentVersion.getId());
        List<PublicOptionDto> optionDtos = allOptions.stream()
                .map(this::toPublicOptionDto)
                .toList();
        List<PublicJobDto> jobDtos = buildPublicJobs(allJobs, allOptions, true);

        List<AgreementTemplateDto> agreements = esignAgreementService
                .resolveEffectiveActiveAgreements(orgId, formId)
                .stream()
                .filter(a -> !"DISABLED".equalsIgnoreCase(a.getRequirementMode()))
                .map(this::toAgreementTemplateDto)
                .toList();

        List<SubOperationDto> subOperations = contentVersion == null ? List.of()
                : subOperationRepository.findByFormVersionIdOrderBySortOrderAsc(contentVersion.getId())
                        .stream().map(payStructureAdminService::toSubOpDto).toList();
        List<RegistrationFeeDto> fees = contentVersion == null ? List.of()
                : feeRepository.findByFormVersionIdOrderBySortOrderAsc(contentVersion.getId())
                        .stream().map(payStructureAdminService::toFeeDto).toList();
        List<RegistrationMerchandiseDto> merchandise = contentVersion == null ? List.of()
                : merchandiseRepository.findByFormVersionIdOrderBySortOrderAsc(contentVersion.getId())
                        .stream().map(payStructureAdminService::toMerchandiseDto).toList();
        RegistrationTaxConfigDto taxConfig = contentVersion == null ? null
                : taxConfigRepository.findByFormVersionId(contentVersion.getId())
                        .map(payStructureAdminService::toTaxConfigDto)
                        .orElse(null);

        return PublicFormResponseDto.builder()
                .id(form.getId())
                .orgId(form.getOrgId())
                .slug(form.getSlug())
                .title(form.getTitle())
                .description(form.getDescription())
                .detailsHtml(form.getDetailsHtml())
                .formMode(form.getFormMode())
                .externalEventId(form.getExternalEventId())
                .tournamentId(form.getTournamentId())
                .eventTimezone(form.getEventTimezone())
                .goLiveAtUtc(form.getGoLiveAtUtc())
                .isActive(form.getIsActive())
                .live(cutoffWindowEvaluator.isFormLive(form))
                .previewAllowed(true)
                .activeVersionId(contentVersion != null ? contentVersion.getId() : null)
                .activeVersion(publishedVersion)
                .publishedVersion(publishedVersion)
                .hasDraft(hasDraft)
                .schemaJson(contentVersion != null ? contentVersion.getSchemaJson() : null)
                .logicRulesJson(contentVersion != null ? contentVersion.getLogicRulesJson() : null)
                .configJson(contentVersion != null ? contentVersion.getConfigJson() : null)
                .cutoffWindowsJson(contentVersion != null ? contentVersion.getCutoffWindowsJson() : null)
                .ranks(form.getRanksJson() != null ? form.getRanksJson() : List.of())
                .rankCategories(form.getRankCategoriesJson() != null ? form.getRankCategoriesJson() : List.of())
                .activeWindow(contentVersion != null ? cutoffWindowEvaluator.resolveActiveWindow(contentVersion.getCutoffWindowsJson()) : null)
                .jobs(jobDtos)
                .options(optionDtos)
                .agreements(agreements)
                .availableRoles(registrationRoleService.listRolesForForm(orgId, formId))
                .subOperations(subOperations)
                .fees(fees)
                .merchandise(merchandise)
                .taxConfig(taxConfig)
                .build();
    }

    private static final Set<String> VALID_ENFORCEMENT_POLICIES = Set.of("STATUS_ONLY", "SOFT_WARN", "HARD_BLOCK");

    @Transactional
    public AgreementTemplate createAgreementVersion(UUID orgId, AdminAgreementCreateRequestDto req) {
        UUID formId = req.getFormId();
        if (formId != null) {
            RegistrationForm form = formRepository.findById(formId)
                    .orElseThrow(() -> new EntityNotFoundException("Form not found: " + formId));
            if (!form.getOrgId().equals(orgId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Form belongs to another organization");
            }
        }

        String templateKey = req.getTemplateKey().trim();
        String enforcementPolicy = req.getEnforcementPolicy() != null && !req.getEnforcementPolicy().isBlank()
                ? req.getEnforcementPolicy().trim().toUpperCase(Locale.ROOT)
                : "STATUS_ONLY";
        if (!VALID_ENFORCEMENT_POLICIES.contains(enforcementPolicy)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Invalid enforcementPolicy: " + req.getEnforcementPolicy());
        }

        int nextVersion = (formId != null
                ? agreementTemplateRepository.findTopByOrgIdAndFormIdAndTemplateKeyOrderByVersionDesc(orgId, formId, templateKey)
                : agreementTemplateRepository.findTopByOrgIdAndFormIdIsNullAndTemplateKeyOrderByVersionDesc(orgId, templateKey))
                .map(t -> t.getVersion() + 1)
                .orElse(1);

        List<AgreementTemplate> priorActive = formId != null
                ? agreementTemplateRepository.findByOrgIdAndFormIdAndTemplateKeyAndIsActiveTrue(orgId, formId, templateKey)
                : agreementTemplateRepository.findByOrgIdAndFormIdIsNullAndTemplateKeyAndIsActiveTrue(orgId, templateKey);
        for (AgreementTemplate prior : priorActive) {
            prior.setIsActive(false);
        }
        if (!priorActive.isEmpty()) {
            agreementTemplateRepository.saveAll(priorActive);
        }

        String hash = esignAgreementService.sha256Hex(req.getBodyHtml());
        JsonNode visibleToRolesJson = req.getVisibleToRoles() != null
                ? objectMapper.valueToTree(req.getVisibleToRoles())
                : objectMapper.createArrayNode();

        AgreementTemplate template = AgreementTemplate.builder()
                .orgId(orgId)
                .formId(formId)
                .templateKey(templateKey)
                .version(nextVersion)
                .type(req.getType().trim())
                .ageRule(req.getAgeRule() != null ? req.getAgeRule() : "ALL_AGES")
                .requirementMode(req.getRequirementMode() != null ? req.getRequirementMode() : "REQUIRED")
                .title(req.getTitle().trim())
                .summaryBulletsJson(req.getSummaryBulletsJson() != null ? req.getSummaryBulletsJson() : objectMapper.createArrayNode())
                .bodyHtml(req.getBodyHtml())
                .contentHash(hash)
                .visibleToRolesJson(visibleToRolesJson)
                .enforcementPolicy(enforcementPolicy)
                .requiresResign(Boolean.TRUE.equals(req.getRequiresResign()))
                .isActive(req.getIsActive() != null ? req.getIsActive() : true)
                .build();
        AgreementTemplate savedTemplate = agreementTemplateRepository.save(template);
        String eventType = "MEDICAL_RELEASE".equalsIgnoreCase(savedTemplate.getType())
                ? "medical_release.saved"
                : "agreement.created";
        ObjectNode meta = objectMapper.createObjectNode();
        meta.put("version", savedTemplate.getVersion());
        meta.put("templateKey", savedTemplate.getTemplateKey());
        trackingService.recordAdminEvent(orgId, formId, null, eventType,
                "AGREEMENT", savedTemplate.getId().toString(), null, null, meta);
        return savedTemplate;
    }

    @Transactional(readOnly = true)
    public List<AgreementTemplateDto> listAgreementVersionsForForm(UUID orgId, UUID formId) {
        RegistrationForm form = formRepository.findById(formId)
                .orElseThrow(() -> new EntityNotFoundException("Form not found: " + formId));
        if (!form.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Form belongs to another organization");
        }
        return agreementTemplateRepository.findByOrgIdAndFormIdOrderByTemplateKeyAscVersionDesc(orgId, formId)
                .stream()
                .map(this::toAgreementTemplateDto)
                .toList();
    }

    private AgreementTemplateDto toAgreementTemplateDto(AgreementTemplate a) {
        return AgreementTemplateDto.builder()
                .id(a.getId())
                .formId(a.getFormId())
                .templateKey(a.getTemplateKey())
                .version(a.getVersion())
                .type(a.getType())
                .ageRule(a.getAgeRule())
                .requirementMode(a.getRequirementMode())
                .title(a.getTitle())
                .summaryBulletsJson(a.getSummaryBulletsJson())
                .bodyHtml(a.getBodyHtml())
                .contentHash(a.getContentHash())
                .visibleToRoles(registrationRoleService.extractVisibleToRoles(a.getVisibleToRolesJson()))
                .enforcementPolicy(a.getEnforcementPolicy())
                .requiresResign(a.getRequiresResign())
                .isActive(a.getIsActive())
                .build();
    }

    @Transactional(readOnly = true)
    public List<AgreementTemplate> listAgreementsByOrg(UUID orgId) {
        return agreementTemplateRepository.findByOrgIdOrderByTemplateKeyAscVersionDesc(orgId);
    }

    @Transactional
    public FormAccountQuota upsertAccountQuota(UUID orgId, UUID formId, AdminQuotaUpsertRequestDto req) {
        RegistrationForm form = formRepository.findById(formId)
                .orElseThrow(() -> new EntityNotFoundException("Form not found: " + formId));
        if (!form.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Form belongs to another organization");
        }
        FormAccountQuota quota = quotaRepository.findByFormIdAndAccountUserId(formId, req.getAccountUserId())
                .orElseGet(() -> FormAccountQuota.builder()
                        .form(form)
                        .accountUserId(req.getAccountUserId())
                        .build());
        quota.setOverrideMaxSubmissions(req.getOverrideMaxSubmissions());
        FormAccountQuota savedQuota = quotaRepository.save(quota);
        ObjectNode meta = objectMapper.createObjectNode();
        if (savedQuota.getOverrideMaxSubmissions() != null) {
            meta.put("overrideMaxSubmissions", savedQuota.getOverrideMaxSubmissions());
        }
        trackingService.recordAdminEvent(orgId, formId, null, "quota.upserted",
                "QUOTA", savedQuota.getId().toString(), null, null, meta);
        return savedQuota;
    }
}
