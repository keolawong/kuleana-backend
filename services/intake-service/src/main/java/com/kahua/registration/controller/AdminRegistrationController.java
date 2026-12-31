package com.kahua.registration.controller;

import com.kahua.registration.dto.*;
import com.kahua.registration.entity.AgreementTemplate;
import com.kahua.registration.entity.FormAccountQuota;
import com.kahua.registration.entity.RegistrationForm;
import com.kahua.registration.entity.RegistrationFormVersion;
import com.kahua.registration.service.PayStructureAdminService;
import com.kahua.registration.service.QuestionCategoryService;
import com.kahua.registration.service.RegistrationFormService;
import com.kahua.registration.service.RegistrationRoleService;
import com.kahua.registration.service.RegistrationSubmissionService;
import com.kahua.registration.security.IntakeTenantUtil;
import com.kuleanasystems.security.annotation.PlatformScope;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/registration/admin")
@RequiresAccess(app = SubApp.INTAKE, minTier = AccessTier.MANAGER)
@PreAuthorize("hasAnyRole('ORG_ADMIN', 'KULE_SUPER_ADMIN', 'ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER') or hasAnyAuthority('APP_INTAKE_ORG_ADMIN', 'APP_INTAKE_MANAGER', 'APP_INTAKE_APPROVER')")
@RequiredArgsConstructor
public class AdminRegistrationController {

    private final RegistrationFormService formService;
    private final RegistrationSubmissionService submissionService;
    private final RegistrationRoleService roleService;
    private final QuestionCategoryService questionCategoryService;
    private final PayStructureAdminService payStructureAdminService;

    @GetMapping("/forms/all")
    @PlatformScope
    public ResponseEntity<List<RegistrationForm>> listAllFormsPlatformScope() {
        return ResponseEntity.ok(formService.listAllForms());
    }

    @GetMapping("/forms")
    public ResponseEntity<List<RegistrationForm>> listForms(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = IntakeTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        if (orgId == null) {
            return ResponseEntity.ok(formService.listAllForms());
        }
        return ResponseEntity.ok(formService.listFormsByOrg(orgId));
    }

    @GetMapping("/forms/{formId}")
    public ResponseEntity<PublicFormResponseDto> getFormDetail(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(formService.getAdminFormDetail(orgId, formId));
    }

    @PostMapping("/forms")
    public ResponseEntity<RegistrationForm> createForm(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminFormCreateRequestDto request,
            Authentication auth) {
        String targetOrg = request.getOrgId() != null ? request.getOrgId().toString() : orgIdHeader;
        UUID orgId = resolveRequiredOrgId(targetOrg, auth);
        return ResponseEntity.status(HttpStatus.CREATED).body(formService.createForm(orgId, request));
    }

    @PutMapping("/forms/{formId}")
    public ResponseEntity<PublicFormResponseDto> updateForm(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminFormSaveRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(formService.saveForm(orgId, formId, request));
    }

    @PostMapping("/forms/{formId}/versions")
    public ResponseEntity<RegistrationFormVersion> createFormVersion(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminFormVersionCreateRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.status(HttpStatus.CREATED).body(formService.createFormVersion(orgId, formId, request));
    }

    @PutMapping("/quotas/{formId}")
    public ResponseEntity<FormAccountQuota> upsertQuota(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminQuotaUpsertRequestDto request,
            Authentication auth) {
        String targetOrg = request.getOrgId() != null ? request.getOrgId().toString() : orgIdHeader;
        UUID orgId = resolveRequiredOrgId(targetOrg, auth);
        return ResponseEntity.ok(formService.upsertAccountQuota(orgId, formId, request));
    }

    @GetMapping("/agreements")
    public ResponseEntity<List<AgreementTemplate>> listAgreements(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(formService.listAgreementsByOrg(orgId));
    }

    @PostMapping("/agreements")
    public ResponseEntity<AgreementTemplate> createAgreement(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminAgreementCreateRequestDto request,
            Authentication auth) {
        String targetOrg = request.getOrgId() != null ? request.getOrgId().toString() : orgIdHeader;
        UUID orgId = resolveRequiredOrgId(targetOrg, auth);
        return ResponseEntity.status(HttpStatus.CREATED).body(formService.createAgreementVersion(orgId, request));
    }

    @GetMapping("/forms/{formId}/agreements/versions")
    public ResponseEntity<List<AgreementTemplateDto>> listAgreementVersionsForForm(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(formService.listAgreementVersionsForForm(orgId, formId));
    }

    @GetMapping("/submissions")
    public ResponseEntity<List<AdminSubmissionResponseDto>> listSubmissions(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestParam(required = false) UUID formId,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(submissionService.listAdminSubmissions(orgId, formId));
    }

    @GetMapping("/submissions/{id}")
    public ResponseEntity<AdminSubmissionResponseDto> getSubmission(
            @PathVariable UUID id,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(submissionService.getAdminSubmission(orgId, id));
    }

    @PatchMapping("/submissions/{id}")
    public ResponseEntity<AdminSubmissionResponseDto> patchSubmission(
            @PathVariable UUID id,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminSubmissionPatchRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(submissionService.patchAdminSubmission(orgId, id, auth.getName(), request));
    }

    @GetMapping("/forms/{formId}/roles")
    public ResponseEntity<List<RegistrationRoleDto>> listRoles(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(roleService.listRolesForForm(orgId, formId));
    }

    @PostMapping("/forms/{formId}/roles")
    public ResponseEntity<RegistrationRoleDto> createRole(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminRoleCreateRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.status(HttpStatus.CREATED).body(roleService.createRole(orgId, formId, request));
    }

    @PutMapping("/roles/{roleId}")
    public ResponseEntity<RegistrationRoleDto> updateRole(
            @PathVariable UUID roleId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminRoleUpdateRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(roleService.updateRole(orgId, roleId, request));
    }

    @DeleteMapping("/roles/{roleId}")
    public ResponseEntity<Void> deleteRole(
            @PathVariable UUID roleId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        roleService.deleteRole(orgId, roleId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/forms/{formId}/user-roles")
    public ResponseEntity<List<RegistrationUserRoleDto>> listUserRoles(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(roleService.listUserRolesForForm(orgId, formId));
    }

    @PutMapping("/forms/{formId}/user-roles/{accountUserId}")
    public ResponseEntity<List<RegistrationUserRoleDto>> assignUserRoles(
            @PathVariable UUID formId,
            @PathVariable String accountUserId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminUserRoleAssignRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(roleService.assignUserRoles(orgId, formId, accountUserId, auth.getName(), request));
    }

    @GetMapping("/forms/{formId}/role-links")
    public ResponseEntity<List<RegistrationRoleLinkDto>> listRoleLinks(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(roleService.listRoleLinksForForm(orgId, formId));
    }

    @PostMapping("/forms/{formId}/role-links")
    public ResponseEntity<RegistrationRoleLinkDto> createRoleLink(
            @PathVariable UUID formId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminRoleLinkCreateRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.status(HttpStatus.CREATED).body(roleService.createRoleLink(orgId, formId, request));
    }

    @PutMapping("/role-links/{linkId}")
    public ResponseEntity<RegistrationRoleLinkDto> updateRoleLink(
            @PathVariable UUID linkId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminRoleLinkUpdateRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(roleService.updateRoleLink(orgId, linkId, request));
    }

    @DeleteMapping("/role-links/{linkId}")
    public ResponseEntity<Void> deleteRoleLink(
            @PathVariable UUID linkId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        roleService.deleteRoleLink(orgId, linkId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/question-categories")
    public ResponseEntity<List<QuestionCategoryDto>> listQuestionCategories(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestParam(defaultValue = "false") boolean includeArchived,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(questionCategoryService.listCategories(orgId, includeArchived));
    }

    @PostMapping("/question-categories")
    @PreAuthorize("hasAnyRole('ORG_ADMIN', 'KULE_SUPER_ADMIN', 'ADMIN', 'SUPERADMIN', 'SUPER_ADMIN') or hasAuthority('APP_INTAKE_ORG_ADMIN')")
    public ResponseEntity<QuestionCategoryDto> createQuestionCategory(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody QuestionCategoryRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(questionCategoryService.createCategory(orgId, request));
    }

    @PutMapping("/question-categories/{categoryId}")
    @PreAuthorize("hasAnyRole('ORG_ADMIN', 'KULE_SUPER_ADMIN', 'ADMIN', 'SUPERADMIN', 'SUPER_ADMIN') or hasAuthority('APP_INTAKE_ORG_ADMIN')")
    public ResponseEntity<QuestionCategoryDto> updateQuestionCategory(
            @PathVariable UUID categoryId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody QuestionCategoryRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(questionCategoryService.updateCategory(orgId, categoryId, request));
    }

    @DeleteMapping("/question-categories/{categoryId}")
    @PreAuthorize("hasAnyRole('ORG_ADMIN', 'KULE_SUPER_ADMIN', 'ADMIN', 'SUPERADMIN', 'SUPER_ADMIN') or hasAuthority('APP_INTAKE_ORG_ADMIN')")
    public ResponseEntity<QuestionCategoryDto> deleteOrArchiveQuestionCategory(
            @PathVariable UUID categoryId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return questionCategoryService.deleteOrArchiveCategory(orgId, categoryId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    // --- Sub-Operations ---

    @GetMapping("/forms/{formId}/versions/{versionId}/sub-operations")
    public ResponseEntity<List<SubOperationDto>> listSubOperations(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(payStructureAdminService.listSubOperations(orgId, formId, versionId));
    }

    @PostMapping("/forms/{formId}/versions/{versionId}/sub-operations")
    public ResponseEntity<SubOperationDto> createSubOperation(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminSubOperationRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(payStructureAdminService.createSubOperation(orgId, formId, versionId, request));
    }

    @PutMapping("/forms/{formId}/versions/{versionId}/sub-operations/{subOpId}")
    public ResponseEntity<SubOperationDto> updateSubOperation(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @PathVariable UUID subOpId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminSubOperationRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(payStructureAdminService.updateSubOperation(orgId, formId, versionId, subOpId, request));
    }

    @DeleteMapping("/forms/{formId}/versions/{versionId}/sub-operations/{subOpId}")
    public ResponseEntity<Void> deleteSubOperation(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @PathVariable UUID subOpId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        payStructureAdminService.deleteSubOperation(orgId, formId, versionId, subOpId);
        return ResponseEntity.noContent().build();
    }

    // --- Fees ---

    @GetMapping("/forms/{formId}/versions/{versionId}/fees")
    public ResponseEntity<List<RegistrationFeeDto>> listFees(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(payStructureAdminService.listFees(orgId, formId, versionId));
    }

    @PostMapping("/forms/{formId}/versions/{versionId}/fees")
    public ResponseEntity<RegistrationFeeDto> createFee(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminFeeRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(payStructureAdminService.createFee(orgId, formId, versionId, request));
    }

    @PutMapping("/forms/{formId}/versions/{versionId}/fees/{feeId}")
    public ResponseEntity<RegistrationFeeDto> updateFee(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @PathVariable UUID feeId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminFeeRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(payStructureAdminService.updateFee(orgId, formId, versionId, feeId, request));
    }

    @DeleteMapping("/forms/{formId}/versions/{versionId}/fees/{feeId}")
    public ResponseEntity<Void> deleteFee(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @PathVariable UUID feeId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        payStructureAdminService.deleteFee(orgId, formId, versionId, feeId);
        return ResponseEntity.noContent().build();
    }

    // --- Merchandise ---

    @GetMapping("/forms/{formId}/versions/{versionId}/merchandise")
    public ResponseEntity<List<RegistrationMerchandiseDto>> listMerchandise(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(payStructureAdminService.listMerchandise(orgId, formId, versionId));
    }

    @PostMapping("/forms/{formId}/versions/{versionId}/merchandise")
    public ResponseEntity<RegistrationMerchandiseDto> createMerchandise(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminMerchandiseRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(payStructureAdminService.createMerchandise(orgId, formId, versionId, request));
    }

    @PutMapping("/forms/{formId}/versions/{versionId}/merchandise/{merchId}")
    public ResponseEntity<RegistrationMerchandiseDto> updateMerchandise(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @PathVariable UUID merchId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminMerchandiseRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(payStructureAdminService.updateMerchandise(orgId, formId, versionId, merchId, request));
    }

    @DeleteMapping("/forms/{formId}/versions/{versionId}/merchandise/{merchId}")
    public ResponseEntity<Void> deleteMerchandise(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @PathVariable UUID merchId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        payStructureAdminService.deleteMerchandise(orgId, formId, versionId, merchId);
        return ResponseEntity.noContent().build();
    }

    // --- Tax Config ---

    @GetMapping("/forms/{formId}/versions/{versionId}/tax-config")
    public ResponseEntity<RegistrationTaxConfigDto> getTaxConfig(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(payStructureAdminService.getTaxConfig(orgId, formId, versionId));
    }

    @PutMapping("/forms/{formId}/versions/{versionId}/tax-config")
    public ResponseEntity<RegistrationTaxConfigDto> upsertTaxConfig(
            @PathVariable UUID formId,
            @PathVariable UUID versionId,
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @Valid @RequestBody AdminTaxConfigRequestDto request,
            Authentication auth) {
        UUID orgId = resolveRequiredOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(payStructureAdminService.upsertTaxConfig(orgId, formId, versionId, request));
    }

    private UUID resolveRequiredOrgId(String orgIdHeader, Authentication auth) {
        UUID orgId = IntakeTenantUtil.resolveEffectiveOrgId(orgIdHeader);
        if (orgId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "X-Org-Id header is required");
        }
        return orgId;
    }
}
