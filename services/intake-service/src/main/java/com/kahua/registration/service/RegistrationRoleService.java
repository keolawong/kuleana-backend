package com.kahua.registration.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import com.kahua.registration.dto.*;
import com.kahua.registration.entity.*;
import com.kahua.registration.repository.*;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class RegistrationRoleService {

    public record ResolvedRolesResult(List<String> activeRoles, String appliedLinkCode) {}

    private final RegistrationFormRepository formRepository;
    private final RegistrationRoleRepository roleRepository;
    private final RegistrationUserRoleRepository userRoleRepository;
    private final RegistrationRoleLinkRepository roleLinkRepository;
    private final ObjectMapper objectMapper;
    private final IntakeTrackingService trackingService;

    public String resolveEffectiveEventKey(RegistrationForm form) {
        if (form.getExternalEventId() != null && !form.getExternalEventId().isBlank()) {
            return form.getExternalEventId().trim();
        }
        return "FORM:" + form.getId();
    }

    @Transactional(readOnly = true)
    public ResolvedRolesResult resolveActiveRoles(RegistrationForm form, String accountUserId, String linkCode) {
        UUID orgId = form.getOrgId();
        String eventKey = resolveEffectiveEventKey(form);

        Set<String> resolvedCodes = new LinkedHashSet<>();
        String appliedLinkCode = null;

        if (linkCode != null && !linkCode.isBlank()) {
            Optional<RegistrationRoleLink> linkOpt = roleLinkRepository
                    .findByFormIdAndLinkCodeIgnoreCaseAndIsActiveTrue(form.getId(), linkCode.trim());
            if (linkOpt.isPresent()) {
                RegistrationRoleLink link = linkOpt.get();
                appliedLinkCode = link.getLinkCode();
                List<UUID> roleIds = extractUuidList(link.getRoleIdsJson());
                if (!roleIds.isEmpty()) {
                    roleRepository.findByIdIn(roleIds).stream()
                            .filter(r -> r.getOrgId().equals(orgId) && r.getExternalEventId().equals(eventKey))
                            .map(RegistrationRole::getCode)
                            .forEach(resolvedCodes::add);
                }
            } else {
                // Unknown or inactive link falls back to default roles without setting appliedLinkCode
                roleRepository.findByOrgIdAndExternalEventIdAndIsDefaultTrue(orgId, eventKey).stream()
                        .map(RegistrationRole::getCode)
                        .forEach(resolvedCodes::add);
            }
        } else {
            roleRepository.findByOrgIdAndExternalEventIdAndIsDefaultTrue(orgId, eventKey).stream()
                    .map(RegistrationRole::getCode)
                    .forEach(resolvedCodes::add);
        }

        // Always union with user's admin-assigned roles for this event (exclude SYSTEM_QUESTION_RULE so question-derived roles are re-evaluated from answers)
        if (accountUserId != null && !accountUserId.isBlank()) {
            userRoleRepository.findWithRoleByOrgAndEventAndUser(orgId, eventKey, accountUserId).stream()
                    .filter(ur -> !"SYSTEM_QUESTION_RULE".equals(ur.getAssignedByUserId()))
                    .map(ur -> ur.getRole().getCode())
                    .forEach(resolvedCodes::add);
        }

        return new ResolvedRolesResult(List.copyOf(resolvedCodes), appliedLinkCode);
    }

    @Transactional(readOnly = true)
    public List<String> resolveValidRoleCodes(RegistrationForm form, Collection<String> candidateRoleCodes) {
        if (candidateRoleCodes == null || candidateRoleCodes.isEmpty()) {
            return List.of();
        }
        Set<String> normalizedCandidates = candidateRoleCodes.stream()
                .filter(Objects::nonNull)
                .map(s -> s.trim().toUpperCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
        if (normalizedCandidates.isEmpty()) {
            return List.of();
        }
        UUID orgId = form.getOrgId();
        String eventKey = resolveEffectiveEventKey(form);
        return roleRepository.findByOrgIdAndExternalEventIdOrderByCodeAsc(orgId, eventKey).stream()
                .filter(r -> normalizedCandidates.contains(r.getCode().trim().toUpperCase(Locale.ROOT)))
                .map(RegistrationRole::getCode)
                .toList();
    }

    @Transactional
    public List<String> syncQuestionAssignedRoles(
            RegistrationForm form,
            String accountUserId,
            Collection<String> earnedRoleCodes) {
        Set<String> normalizedEarned = earnedRoleCodes == null ? Set.of() : earnedRoleCodes.stream()
                .filter(Objects::nonNull)
                .map(s -> s.trim().toUpperCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());

        UUID orgId = form.getOrgId();
        String eventKey = resolveEffectiveEventKey(form);

        List<RegistrationRole> matchedRoles = normalizedEarned.isEmpty()
                ? List.of()
                : roleRepository.findByOrgIdAndExternalEventIdOrderByCodeAsc(orgId, eventKey).stream()
                        .filter(r -> normalizedEarned.contains(r.getCode().trim().toUpperCase(Locale.ROOT)))
                        .toList();

        if (accountUserId != null && !accountUserId.isBlank()) {
            List<RegistrationUserRole> existingUserRoles = userRoleRepository
                    .findWithRoleByOrgAndEventAndUser(orgId, eventKey, accountUserId);

            Set<UUID> matchedRoleIds = matchedRoles.stream()
                    .map(RegistrationRole::getId)
                    .collect(Collectors.toSet());

            List<RegistrationUserRole> toDelete = existingUserRoles.stream()
                    .filter(ur -> "SYSTEM_QUESTION_RULE".equals(ur.getAssignedByUserId()))
                    .filter(ur -> !matchedRoleIds.contains(ur.getRole().getId()))
                    .toList();
            if (!toDelete.isEmpty()) {
                userRoleRepository.deleteAll(toDelete);
                userRoleRepository.flush();
            }

            Set<UUID> existingRoleIds = existingUserRoles.stream()
                    .filter(ur -> !toDelete.contains(ur))
                    .map(ur -> ur.getRole().getId())
                    .collect(Collectors.toSet());

            List<RegistrationUserRole> toSave = new ArrayList<>();
            for (RegistrationRole role : matchedRoles) {
                if (!existingRoleIds.contains(role.getId())) {
                    toSave.add(RegistrationUserRole.builder()
                            .orgId(orgId)
                            .externalEventId(eventKey)
                            .accountUserId(accountUserId)
                            .role(role)
                            .assignedByUserId("SYSTEM_QUESTION_RULE")
                            .build());
                }
            }
            if (!toSave.isEmpty()) {
                userRoleRepository.saveAll(toSave);
            }
        }

        return matchedRoles.stream().map(RegistrationRole::getCode).toList();
    }

    @Transactional
    public List<String> grantQuestionAssignedRoles(
            RegistrationForm form,
            String accountUserId,
            Collection<String> candidateRoleCodes) {
        if (candidateRoleCodes == null || candidateRoleCodes.isEmpty()) {
            return List.of();
        }
        Set<String> normalizedCandidates = candidateRoleCodes.stream()
                .filter(Objects::nonNull)
                .map(s -> s.trim().toUpperCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
        if (normalizedCandidates.isEmpty()) {
            return List.of();
        }

        UUID orgId = form.getOrgId();
        String eventKey = resolveEffectiveEventKey(form);

        List<RegistrationRole> matchedRoles = roleRepository
                .findByOrgIdAndExternalEventIdOrderByCodeAsc(orgId, eventKey)
                .stream()
                .filter(r -> normalizedCandidates.contains(r.getCode().trim().toUpperCase(Locale.ROOT)))
                .toList();

        if (matchedRoles.isEmpty()) {
            return List.of();
        }

        if (accountUserId != null && !accountUserId.isBlank()) {
            Set<UUID> existingRoleIds = userRoleRepository
                    .findWithRoleByOrgAndEventAndUser(orgId, eventKey, accountUserId)
                    .stream()
                    .map(ur -> ur.getRole().getId())
                    .collect(Collectors.toSet());

            List<RegistrationUserRole> toSave = new ArrayList<>();
            for (RegistrationRole role : matchedRoles) {
                if (!existingRoleIds.contains(role.getId())) {
                    toSave.add(RegistrationUserRole.builder()
                            .orgId(orgId)
                            .externalEventId(eventKey)
                            .accountUserId(accountUserId)
                            .role(role)
                            .assignedByUserId("SYSTEM_QUESTION_RULE")
                            .build());
                }
            }
            if (!toSave.isEmpty()) {
                userRoleRepository.saveAll(toSave);
            }
        }

        return matchedRoles.stream().map(RegistrationRole::getCode).toList();
    }

    public boolean isOptionVisibleToRoles(RegistrationOption option, Collection<String> activeRoles) {
        return isVisibleToRoles(option.getVisibleToRolesJson(), activeRoles);
    }

    public boolean isAgreementVisibleToRoles(AgreementTemplate agreement, Collection<String> activeRoles) {
        return isVisibleToRoles(agreement.getVisibleToRolesJson(), activeRoles);
    }

    public boolean isVisibleToRoles(JsonNode visibleNode, Collection<String> activeRoles) {
        if (visibleNode == null || !visibleNode.isArray() || visibleNode.isEmpty()) {
            return true;
        }
        if (activeRoles == null || activeRoles.isEmpty()) {
            return false;
        }
        Set<String> normalizedActive = activeRoles.stream()
                .filter(Objects::nonNull)
                .map(s -> s.trim().toUpperCase(Locale.ROOT))
                .collect(Collectors.toSet());
        for (JsonNode item : visibleNode) {
            String code = item.asText("").trim().toUpperCase(Locale.ROOT);
            if (!code.isEmpty() && normalizedActive.contains(code)) {
                return true;
            }
        }
        return false;
    }

    public List<String> extractVisibleToRoles(JsonNode visibleToRolesJson) {
        if (visibleToRolesJson == null || !visibleToRolesJson.isArray()) {
            return List.of();
        }
        List<String> list = new ArrayList<>();
        for (JsonNode item : visibleToRolesJson) {
            String text = item.asText("").trim();
            if (!text.isEmpty()) {
                list.add(text);
            }
        }
        return list;
    }

    @Transactional(readOnly = true)
    public List<RegistrationRoleDto> listRolesForForm(UUID orgId, UUID formId) {
        RegistrationForm form = requireFormForOrg(orgId, formId);
        String eventKey = resolveEffectiveEventKey(form);
        return roleRepository.findByOrgIdAndExternalEventIdOrderByCodeAsc(orgId, eventKey).stream()
                .map(this::toRoleDto)
                .toList();
    }

    @Transactional
    public RegistrationRoleDto createRole(UUID orgId, UUID formId, AdminRoleCreateRequestDto req) {
        RegistrationForm form = requireFormForOrg(orgId, formId);
        String eventKey = resolveEffectiveEventKey(form);
        String normalizedCode = req.getCode().trim().toUpperCase(Locale.ROOT);

        if (roleRepository.findByOrgIdAndExternalEventIdAndCodeIgnoreCase(orgId, eventKey, normalizedCode).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Role code already exists for this event: " + normalizedCode);
        }

        RegistrationRole role = RegistrationRole.builder()
                .orgId(orgId)
                .externalEventId(eventKey)
                .code(normalizedCode)
                .label(req.getLabel().trim())
                .description(req.getDescription())
                .isDefault(Boolean.TRUE.equals(req.getIsDefault()))
                .build();

        RegistrationRole saved = roleRepository.save(role);
        trackingService.recordAdminEvent(orgId, form.getId(), null, "role.created",
                "ROLE", saved.getId().toString(), null, objectMapper.valueToTree(toRoleDto(saved)), null);
        return toRoleDto(saved);
    }

    @Transactional
    public RegistrationRoleDto updateRole(UUID orgId, UUID roleId, AdminRoleUpdateRequestDto req) {
        RegistrationRole role = roleRepository.findById(roleId)
                .orElseThrow(() -> new EntityNotFoundException("Registration role not found: " + roleId));
        if (!role.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Role belongs to another organization");
        }
        JsonNode before = objectMapper.valueToTree(toRoleDto(role));

        if (req.getCode() != null && !req.getCode().isBlank()) {
            String normalizedCode = req.getCode().trim().toUpperCase(Locale.ROOT);
            if (!normalizedCode.equalsIgnoreCase(role.getCode())) {
                roleRepository.findByOrgIdAndExternalEventIdAndCodeIgnoreCase(
                        orgId, role.getExternalEventId(), normalizedCode)
                        .ifPresent(existing -> {
                            throw new ResponseStatusException(HttpStatus.CONFLICT,
                                    "Role code already exists for this event: " + normalizedCode);
                        });
                role.setCode(normalizedCode);
            }
        }
        if (req.getLabel() != null && !req.getLabel().isBlank()) {
            role.setLabel(req.getLabel().trim());
        }
        if (req.getDescription() != null) {
            role.setDescription(req.getDescription());
        }
        if (req.getIsDefault() != null) {
            role.setIsDefault(req.getIsDefault());
        }

        RegistrationRole saved = roleRepository.save(role);
        RegistrationRoleDto afterDto = toRoleDto(saved);
        trackingService.recordAdminEvent(orgId, null, null, "role.updated",
                "ROLE", saved.getId().toString(), before, objectMapper.valueToTree(afterDto), null);
        return afterDto;
    }

    @Transactional
    public void deleteRole(UUID orgId, UUID roleId) {
        RegistrationRole role = roleRepository.findById(roleId)
                .orElseThrow(() -> new EntityNotFoundException("Registration role not found: " + roleId));
        if (!role.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Role belongs to another organization");
        }
        JsonNode before = objectMapper.valueToTree(toRoleDto(role));
        // Only deletes role and cascades registration_user_roles; submissions and signed agreements remain untouched.
        roleRepository.delete(role);
        trackingService.recordAdminEvent(orgId, null, null, "role.deleted",
                "ROLE", roleId.toString(), before, null, null);
    }

    @Transactional(readOnly = true)
    public List<RegistrationUserRoleDto> listUserRolesForForm(UUID orgId, UUID formId) {
        RegistrationForm form = requireFormForOrg(orgId, formId);
        String eventKey = resolveEffectiveEventKey(form);
        return userRoleRepository.findWithRoleByOrgAndEvent(orgId, eventKey).stream()
                .map(this::toUserRoleDto)
                .toList();
    }

    @Transactional
    public List<RegistrationUserRoleDto> assignUserRoles(
            UUID orgId,
            UUID formId,
            String accountUserId,
            String adminUserId,
            AdminUserRoleAssignRequestDto req) {
        RegistrationForm form = requireFormForOrg(orgId, formId);
        String eventKey = resolveEffectiveEventKey(form);

        List<UUID> requestedRoleIds = req.getRoleIds() != null
                ? req.getRoleIds().stream().distinct().toList()
                : List.of();

        List<RegistrationRole> rolesToAssign = validateEventRoles(orgId, eventKey, requestedRoleIds);

        userRoleRepository.deleteByOrgIdAndExternalEventIdAndAccountUserId(orgId, eventKey, accountUserId);
        userRoleRepository.flush();

        if (rolesToAssign.isEmpty()) {
            trackingService.recordAdminEvent(orgId, form.getId(), null, "user_roles.set",
                    "USER_ROLE", accountUserId, null, objectMapper.createArrayNode(), null);
            return List.of();
        }

        List<RegistrationUserRole> saved = new ArrayList<>();
        for (RegistrationRole role : rolesToAssign) {
            saved.add(RegistrationUserRole.builder()
                    .orgId(orgId)
                    .externalEventId(eventKey)
                    .accountUserId(accountUserId)
                    .role(role)
                    .assignedByUserId(adminUserId)
                    .build());
        }
        List<RegistrationUserRoleDto> result = userRoleRepository.saveAll(saved).stream()
                .map(this::toUserRoleDto)
                .toList();
        trackingService.recordAdminEvent(orgId, form.getId(), null, "user_roles.set",
                "USER_ROLE", accountUserId, null, objectMapper.valueToTree(result.stream().map(RegistrationUserRoleDto::getRoleCode).toList()), null);
        return result;
    }

    @Transactional(readOnly = true)
    public List<RegistrationRoleLinkDto> listRoleLinksForForm(UUID orgId, UUID formId) {
        RegistrationForm form = requireFormForOrg(orgId, formId);
        return roleLinkRepository.findByFormIdOrderByCreatedAtUtcDesc(form.getId()).stream()
                .map(this::toRoleLinkDto)
                .toList();
    }

    @Transactional
    public RegistrationRoleLinkDto createRoleLink(UUID orgId, UUID formId, AdminRoleLinkCreateRequestDto req) {
        RegistrationForm form = requireFormForOrg(orgId, formId);
        String eventKey = resolveEffectiveEventKey(form);
        String normalizedLinkCode = req.getLinkCode().trim();

        if (roleLinkRepository.findByFormIdAndLinkCodeIgnoreCase(formId, normalizedLinkCode).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Role link code already exists for this form: " + normalizedLinkCode);
        }

        List<UUID> roleIds = req.getRoleIds() != null ? req.getRoleIds().stream().distinct().toList() : List.of();
        validateEventRoles(orgId, eventKey, roleIds);

        RegistrationRoleLink link = RegistrationRoleLink.builder()
                .orgId(orgId)
                .form(form)
                .linkCode(normalizedLinkCode)
                .label(req.getLabel().trim())
                .roleIdsJson(toUuidArrayNode(roleIds))
                .isActive(req.getIsActive() != null ? req.getIsActive() : true)
                .build();

        RegistrationRoleLinkDto created = toRoleLinkDto(roleLinkRepository.save(link));
        trackingService.recordAdminEvent(orgId, form.getId(), null, "role_link.created",
                "ROLE_LINK", created.getId().toString(), null, objectMapper.valueToTree(created), null);
        return created;
    }

    @Transactional
    public RegistrationRoleLinkDto updateRoleLink(UUID orgId, UUID linkId, AdminRoleLinkUpdateRequestDto req) {
        RegistrationRoleLink link = roleLinkRepository.findById(linkId)
                .orElseThrow(() -> new EntityNotFoundException("Registration role link not found: " + linkId));
        if (!link.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Role link belongs to another organization");
        }
        JsonNode before = objectMapper.valueToTree(toRoleLinkDto(link));

        if (req.getLabel() != null && !req.getLabel().isBlank()) {
            link.setLabel(req.getLabel().trim());
        }
        if (req.getRoleIds() != null) {
            String eventKey = resolveEffectiveEventKey(link.getForm());
            List<UUID> roleIds = req.getRoleIds().stream().distinct().toList();
            validateEventRoles(orgId, eventKey, roleIds);
            link.setRoleIdsJson(toUuidArrayNode(roleIds));
        }
        if (req.getIsActive() != null) {
            link.setIsActive(req.getIsActive());
        }

        RegistrationRoleLinkDto updated = toRoleLinkDto(roleLinkRepository.save(link));
        trackingService.recordAdminEvent(orgId, link.getForm().getId(), null, "role_link.updated",
                "ROLE_LINK", updated.getId().toString(), before, objectMapper.valueToTree(updated), null);
        return updated;
    }

    @Transactional
    public void deleteRoleLink(UUID orgId, UUID linkId) {
        RegistrationRoleLink link = roleLinkRepository.findById(linkId)
                .orElseThrow(() -> new EntityNotFoundException("Registration role link not found: " + linkId));
        if (!link.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Role link belongs to another organization");
        }
        UUID formId = link.getForm().getId();
        roleLinkRepository.delete(link);
        trackingService.recordAdminEvent(orgId, formId, null, "role_link.deleted",
                "ROLE_LINK", linkId.toString(), null, null, null);
    }

    private RegistrationForm requireFormForOrg(UUID orgId, UUID formId) {
        RegistrationForm form = formRepository.findById(formId)
                .orElseThrow(() -> new EntityNotFoundException("Form not found: " + formId));
        if (!form.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Form belongs to another organization");
        }
        return form;
    }

    private List<RegistrationRole> validateEventRoles(UUID orgId, String eventKey, List<UUID> roleIds) {
        if (roleIds.isEmpty()) {
            return List.of();
        }
        List<RegistrationRole> roles = roleRepository.findByIdIn(roleIds);
        if (roles.size() != roleIds.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "One or more roleIds do not exist");
        }
        for (RegistrationRole role : roles) {
            if (!role.getOrgId().equals(orgId) || !role.getExternalEventId().equals(eventKey)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Role " + role.getId() + " does not belong to this event");
            }
        }
        return roles;
    }

    private List<UUID> extractUuidList(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return List.of();
        }
        List<UUID> ids = new ArrayList<>();
        for (JsonNode node : arrayNode) {
            String raw = node.asText("").trim();
            if (!raw.isEmpty()) {
                try {
                    ids.add(UUID.fromString(raw));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        return ids;
    }

    private ArrayNode toUuidArrayNode(List<UUID> ids) {
        ArrayNode array = objectMapper.createArrayNode();
        for (UUID id : ids) {
            array.add(id.toString());
        }
        return array;
    }

    private RegistrationRoleDto toRoleDto(RegistrationRole r) {
        return RegistrationRoleDto.builder()
                .id(r.getId())
                .orgId(r.getOrgId())
                .externalEventId(r.getExternalEventId())
                .code(r.getCode())
                .label(r.getLabel())
                .description(r.getDescription())
                .isDefault(r.getIsDefault())
                .createdAtUtc(r.getCreatedAtUtc())
                .updatedAtUtc(r.getUpdatedAtUtc())
                .build();
    }

    private RegistrationUserRoleDto toUserRoleDto(RegistrationUserRole ur) {
        return RegistrationUserRoleDto.builder()
                .id(ur.getId())
                .orgId(ur.getOrgId())
                .externalEventId(ur.getExternalEventId())
                .accountUserId(ur.getAccountUserId())
                .roleId(ur.getRole().getId())
                .roleCode(ur.getRole().getCode())
                .roleLabel(ur.getRole().getLabel())
                .assignedByUserId(ur.getAssignedByUserId())
                .createdAtUtc(ur.getCreatedAtUtc())
                .build();
    }

    private RegistrationRoleLinkDto toRoleLinkDto(RegistrationRoleLink link) {
        List<UUID> roleIds = extractUuidList(link.getRoleIdsJson());
        List<String> roleCodes = roleIds.isEmpty() ? List.of() : roleRepository.findByIdIn(roleIds).stream()
                .map(RegistrationRole::getCode)
                .toList();
        return RegistrationRoleLinkDto.builder()
                .id(link.getId())
                .orgId(link.getOrgId())
                .formId(link.getForm().getId())
                .linkCode(link.getLinkCode())
                .label(link.getLabel())
                .roleIds(roleIds)
                .roleCodes(roleCodes)
                .isActive(link.getIsActive())
                .createdAtUtc(link.getCreatedAtUtc())
                .build();
    }
}
