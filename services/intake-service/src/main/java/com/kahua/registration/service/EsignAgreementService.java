package com.kahua.registration.service;

import tools.jackson.databind.JsonNode;
import com.kahua.registration.dto.SignedAgreementRequestDto;
import com.kahua.registration.entity.AgreementTemplate;
import com.kahua.registration.entity.RegistrationSubmission;
import com.kahua.registration.entity.SignedAgreement;
import com.kahua.registration.repository.AgreementTemplateRepository;
import com.kahua.registration.repository.SignedAgreementRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@RequiredArgsConstructor
public class EsignAgreementService {

    private final AgreementTemplateRepository agreementTemplateRepository;
    private final SignedAgreementRepository signedAgreementRepository;
    private final ConditionalLogicEvaluator conditionalLogicEvaluator;
    private final RegistrationRoleService registrationRoleService;
    private final Clock clock;

    public record WaiverSummary(String waiverStatus, String enforcementPolicy) {}

    public List<AgreementTemplate> resolveEffectiveActiveAgreements(UUID orgId, UUID formId) {
        List<AgreementTemplate> orgWide = agreementTemplateRepository
                .findByOrgIdAndFormIdIsNullAndIsActiveTrueOrderByTemplateKeyAscVersionDesc(orgId);
        List<AgreementTemplate> formSpecific = formId != null
                ? agreementTemplateRepository.findByOrgIdAndFormIdAndIsActiveTrueOrderByTemplateKeyAscVersionDesc(orgId, formId)
                : List.of();

        Map<String, AgreementTemplate> merged = new LinkedHashMap<>();
        for (AgreementTemplate t : orgWide) {
            merged.putIfAbsent(t.getTemplateKey(), t);
        }
        Map<String, AgreementTemplate> formMap = new LinkedHashMap<>();
        for (AgreementTemplate t : formSpecific) {
            formMap.putIfAbsent(t.getTemplateKey(), t);
        }
        merged.putAll(formMap);

        return merged.values().stream()
                .sorted(Comparator.comparing(AgreementTemplate::getTemplateKey))
                .toList();
    }

    public String sha256Hex(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((content != null ? content : "").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public List<SignedAgreement> verifyAndPersistSignatures(
            RegistrationSubmission submission,
            JsonNode configJson,
            String eventTimezone,
            JsonNode participantProfile,
            List<SignedAgreementRequestDto> requests,
            String ipAddress,
            String userAgent) {
        return verifyAndPersistSignatures(
                submission, configJson, eventTimezone, participantProfile, null, requests, ipAddress, userAgent);
    }

    public List<SignedAgreement> verifyAndPersistSignatures(
            RegistrationSubmission submission,
            JsonNode configJson,
            String eventTimezone,
            JsonNode participantProfile,
            Collection<String> activeRoles,
            List<SignedAgreementRequestDto> requests,
            String ipAddress,
            String userAgent) {

        UUID formId = submission.getForm() != null ? submission.getForm().getId() : null;
        List<AgreementTemplate> activeTemplates = resolveEffectiveActiveAgreements(submission.getOrgId(), formId)
                .stream()
                .filter(t -> !"DISABLED".equalsIgnoreCase(t.getRequirementMode()))
                .toList();

        boolean isMinor = resolveIsMinor(participantProfile, configJson, eventTimezone, requests);

        List<AgreementTemplate> requiredTemplates = activeTemplates.stream()
                .filter(t -> "REQUIRED".equalsIgnoreCase(t.getRequirementMode()))
                .filter(t -> matchesAgeRule(t.getAgeRule(), isMinor))
                .filter(t -> registrationRoleService.isAgreementVisibleToRoles(t, activeRoles))
                .toList();

        Map<UUID, SignedAgreementRequestDto> byTemplateId = new HashMap<>();
        if (requests != null) {
            for (SignedAgreementRequestDto req : requests) {
                byTemplateId.put(req.getTemplateVersionId(), req);
            }
        }

        Set<UUID> existingSignedTemplateIds = new HashSet<>();
        if (submission.getId() != null) {
            for (SignedAgreement sa : signedAgreementRepository.findBySubmissionId(submission.getId())) {
                if (sa.getTemplateVersion() != null) {
                    existingSignedTemplateIds.add(sa.getTemplateVersion().getId());
                }
            }
        }

        for (AgreementTemplate required : requiredTemplates) {
            if (!byTemplateId.containsKey(required.getId()) && !existingSignedTemplateIds.contains(required.getId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Missing required signed agreement: " + required.getTitle());
            }
        }

        if (requests == null || requests.isEmpty()) {
            return List.of();
        }

        Map<UUID, AgreementTemplate> templateMap = new HashMap<>();
        for (AgreementTemplate t : activeTemplates) {
            templateMap.put(t.getId(), t);
        }

        return validateAndSaveSignatures(submission, configJson, eventTimezone, isMinor, templateMap, requests, ipAddress, userAgent);
    }

    public List<SignedAgreement> persistAdditionalSignatures(
            RegistrationSubmission submission,
            JsonNode configJson,
            String eventTimezone,
            JsonNode participantProfile,
            List<SignedAgreementRequestDto> requests,
            String ipAddress,
            String userAgent) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        boolean isMinor = resolveIsMinor(participantProfile, configJson, eventTimezone, requests);
        return validateAndSaveSignatures(submission, configJson, eventTimezone, isMinor, Map.of(), requests, ipAddress, userAgent);
    }

    private List<SignedAgreement> validateAndSaveSignatures(
            RegistrationSubmission submission,
            JsonNode configJson,
            String eventTimezone,
            boolean isMinor,
            Map<UUID, AgreementTemplate> templateMap,
            List<SignedAgreementRequestDto> requests,
            String ipAddress,
            String userAgent) {

        List<SignedAgreement> saved = new ArrayList<>();
        OffsetDateTime now = OffsetDateTime.now(clock);

        for (SignedAgreementRequestDto req : requests) {
            AgreementTemplate template = templateMap.get(req.getTemplateVersionId());
            if (template == null) {
                template = agreementTemplateRepository.findById(req.getTemplateVersionId())
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                "Agreement template not found: " + req.getTemplateVersionId()));
            }
            if (!template.getOrgId().equals(submission.getOrgId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Agreement template belongs to another organization");
            }
            if (template.getFormId() != null && submission.getForm() != null
                    && !template.getFormId().equals(submission.getForm().getId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Agreement template belongs to another form");
            }
            if (!Boolean.TRUE.equals(req.getEsignConsentAccepted())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "ESIGN electronic consent must be accepted for: " + template.getTitle());
            }
            validateSignatureData(req.getSignatureData(), template.getTitle());

            String expectedHash = sha256Hex(template.getBodyHtml());
            if (req.getExpectedSnapshotHash() != null && !req.getExpectedSnapshotHash().isBlank()
                    && !req.getExpectedSnapshotHash().equalsIgnoreCase(expectedHash)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Agreement text has changed; please review and re-sign: " + template.getTitle());
            }

            boolean recordIsMinor = isMinor;
            if (req.getParticipantDob() != null && !req.getParticipantDob().isBlank()) {
                LocalDate dob = LocalDate.parse(req.getParticipantDob().trim());
                LocalDate cutoff = conditionalLogicEvaluator.resolveCutoffDate(configJson, eventTimezone);
                recordIsMinor = ChronoUnit.YEARS.between(dob, cutoff) < 18;
            } else if (req.getIsMinorDeclared() != null) {
                recordIsMinor = req.getIsMinorDeclared();
            }

            if (recordIsMinor) {
                if (req.getSignerRelationship() == null || req.getSignerRelationship().isBlank()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Guardian relationship is required when signing for a minor");
                }
                if (!Boolean.TRUE.equals(req.getGuardianAuthorityAttested())) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Guardian authority attestation is required when signing for a minor");
                }
            }

            String participantName = resolveParticipantName(req, submission);

            SignedAgreement entity = SignedAgreement.builder()
                    .submission(submission)
                    .participantId(req.getParticipantId())
                    .participantName(participantName)
                    .isMinor(recordIsMinor)
                    .esignConsentAccepted(true)
                    .minorAssentName(req.getMinorAssentName())
                    .minorAssentAtUtc(req.getMinorAssentName() != null && !req.getMinorAssentName().isBlank() ? now : null)
                    .signerName(req.getSignerName())
                    .signerRelationship(req.getSignerRelationship())
                    .signatureData(req.getSignatureData().trim())
                    .templateVersion(template)
                    .snapshotHash(expectedHash)
                    .ipAddress(ipAddress)
                    .userAgent(userAgent)
                    .signedAtUtc(now)
                    .build();

            saved.add(signedAgreementRepository.save(entity));
        }

        return saved;
    }

    public WaiverSummary computeWaiverSummary(RegistrationSubmission submission, List<SignedAgreement> signedAgreements) {
        UUID formId = submission.getForm() != null ? submission.getForm().getId() : null;
        List<AgreementTemplate> activeTemplates = resolveEffectiveActiveAgreements(submission.getOrgId(), formId)
                .stream()
                .filter(t -> !"DISABLED".equalsIgnoreCase(t.getRequirementMode()))
                .toList();

        JsonNode configJson = submission.getFormVersion() != null ? submission.getFormVersion().getConfigJson() : null;
        String eventTimezone = submission.getForm() != null ? submission.getForm().getEventTimezone() : null;
        boolean isMinor = resolveIsMinor(submission.getParticipantProfileJson(), configJson, eventTimezone, null);
        List<String> activeRoles = registrationRoleService.extractVisibleToRoles(submission.getActiveRolesJson());

        List<AgreementTemplate> applicableRequired = activeTemplates.stream()
                .filter(t -> "REQUIRED".equalsIgnoreCase(t.getRequirementMode()))
                .filter(t -> matchesAgeRule(t.getAgeRule(), isMinor))
                .filter(t -> registrationRoleService.isAgreementVisibleToRoles(t, activeRoles))
                .toList();

        if (applicableRequired.isEmpty()) {
            return new WaiverSummary("NOT_APPLICABLE", "STATUS_ONLY");
        }

        List<SignedAgreement> safeSigned = signedAgreements != null ? signedAgreements : List.of();
        Set<UUID> signedTemplateIds = new HashSet<>();
        for (SignedAgreement sa : safeSigned) {
            if (sa.getTemplateVersion() != null) {
                signedTemplateIds.add(sa.getTemplateVersion().getId());
            }
        }

        boolean anyUnsigned = false;
        boolean anyResignRequired = false;
        String strictestUnsatisfiedPolicy = null;
        String strictestOverallPolicy = "STATUS_ONLY";

        for (AgreementTemplate active : applicableRequired) {
            strictestOverallPolicy = stricterPolicy(strictestOverallPolicy, active.getEnforcementPolicy());
            String templateStatus = evaluateTemplateStatus(submission.getOrgId(), active, safeSigned, signedTemplateIds);
            if ("UNSIGNED".equals(templateStatus)) {
                anyUnsigned = true;
                strictestUnsatisfiedPolicy = stricterPolicy(strictestUnsatisfiedPolicy, active.getEnforcementPolicy());
            } else if ("RESIGN_REQUIRED".equals(templateStatus)) {
                anyResignRequired = true;
                strictestUnsatisfiedPolicy = stricterPolicy(strictestUnsatisfiedPolicy, active.getEnforcementPolicy());
            }
        }

        String overallStatus = anyUnsigned ? "UNSIGNED" : (anyResignRequired ? "RESIGN_REQUIRED" : "SIGNED");
        String effectivePolicy = strictestUnsatisfiedPolicy != null ? strictestUnsatisfiedPolicy : strictestOverallPolicy;
        return new WaiverSummary(overallStatus, effectivePolicy);
    }

    private String evaluateTemplateStatus(
            UUID orgId,
            AgreementTemplate active,
            List<SignedAgreement> signedAgreements,
            Set<UUID> signedTemplateIds) {
        if (signedTemplateIds.contains(active.getId())) {
            return "SIGNED";
        }

        Integer maxSameScopeVersion = null;
        boolean anyDifferentScopeSigned = false;
        for (SignedAgreement sa : signedAgreements) {
            AgreementTemplate signedTemplate = sa.getTemplateVersion();
            if (signedTemplate == null || !active.getTemplateKey().equals(signedTemplate.getTemplateKey())) {
                continue;
            }
            if (Objects.equals(signedTemplate.getFormId(), active.getFormId())) {
                int v = signedTemplate.getVersion() != null ? signedTemplate.getVersion() : 0;
                if (maxSameScopeVersion == null || v > maxSameScopeVersion) {
                    maxSameScopeVersion = v;
                }
            } else {
                anyDifferentScopeSigned = true;
            }
        }

        if (maxSameScopeVersion != null) {
            int activeVer = active.getVersion() != null ? active.getVersion() : 1;
            if (maxSameScopeVersion >= activeVer) {
                return "SIGNED";
            }
            List<AgreementTemplate> versions = active.getFormId() != null
                    ? agreementTemplateRepository.findByOrgIdAndFormIdAndTemplateKeyOrderByVersionAsc(
                            orgId, active.getFormId(), active.getTemplateKey())
                    : agreementTemplateRepository.findByOrgIdAndFormIdIsNullAndTemplateKeyOrderByVersionAsc(
                            orgId, active.getTemplateKey());
            for (AgreementTemplate v : versions) {
                int verNum = v.getVersion() != null ? v.getVersion() : 0;
                if (verNum > maxSameScopeVersion && verNum <= activeVer && Boolean.TRUE.equals(v.getRequiresResign())) {
                    return "RESIGN_REQUIRED";
                }
            }
            return "SIGNED";
        }

        if (anyDifferentScopeSigned) {
            return Boolean.TRUE.equals(active.getRequiresResign()) ? "RESIGN_REQUIRED" : "SIGNED";
        }

        return "UNSIGNED";
    }

    private String stricterPolicy(String current, String candidate) {
        int currentRank = policyRank(current);
        int candidateRank = policyRank(candidate);
        return candidateRank > currentRank ? normalizePolicy(candidate) : normalizePolicy(current);
    }

    private int policyRank(String policy) {
        if (policy == null) return 0;
        return switch (policy.toUpperCase(Locale.ROOT)) {
            case "HARD_BLOCK" -> 3;
            case "SOFT_WARN" -> 2;
            case "STATUS_ONLY" -> 1;
            default -> 0;
        };
    }

    private String normalizePolicy(String policy) {
        if (policy == null || policy.isBlank()) {
            return "STATUS_ONLY";
        }
        return policy.trim().toUpperCase(Locale.ROOT);
    }

    private void validateSignatureData(String signatureData, String title) {
        if (signatureData == null || signatureData.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Signature data is required for: " + title);
        }
        String trimmed = signatureData.trim();
        if (trimmed.startsWith("data:image/")) {
            int commaIdx = trimmed.indexOf(",");
            if (!trimmed.contains(";base64,") || commaIdx < 0 || trimmed.substring(commaIdx + 1).isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Invalid drawn signature image payload for: " + title);
            }
        }
    }

    private String resolveParticipantName(SignedAgreementRequestDto req, RegistrationSubmission submission) {
        if (req.getParticipantName() != null && !req.getParticipantName().isBlank()) {
            return req.getParticipantName().trim();
        }
        if (req.getSignerName() != null && !req.getSignerName().isBlank()) {
            return req.getSignerName().trim();
        }
        if (submission != null && submission.getAccountUserId() != null && !submission.getAccountUserId().isBlank()) {
            return submission.getAccountUserId().trim();
        }
        return "Participant";
    }

    private boolean resolveIsMinor(JsonNode participantProfile, JsonNode configJson, String eventTimezone,
                                   List<SignedAgreementRequestDto> requests) {
        String dobStr = participantProfile != null ? participantProfile.path("dob").asText("") : "";
        if (dobStr.isBlank() && requests != null) {
            dobStr = requests.stream()
                    .map(SignedAgreementRequestDto::getParticipantDob)
                    .filter(s -> s != null && !s.isBlank())
                    .findFirst()
                    .orElse("");
        }
        if (dobStr.isBlank()) {
            if (requests != null) {
                return requests.stream()
                        .map(SignedAgreementRequestDto::getIsMinorDeclared)
                        .filter(Objects::nonNull)
                        .anyMatch(Boolean.TRUE::equals);
            }
            return false;
        }
        LocalDate dob = LocalDate.parse(dobStr.trim());
        LocalDate cutoff = conditionalLogicEvaluator.resolveCutoffDate(configJson, eventTimezone);
        return ChronoUnit.YEARS.between(dob, cutoff) < 18;
    }

    private boolean matchesAgeRule(String ageRule, boolean isMinor) {
        if (ageRule == null) return true;
        return switch (ageRule.toUpperCase()) {
            case "MINOR_ONLY", "<18" -> isMinor;
            case "ADULT_ONLY", "18+" -> !isMinor;
            default -> true;
        };
    }
}
