package com.kahua.registration.service;

import com.kahua.registration.dto.*;
import com.kahua.registration.entity.*;
import com.kahua.registration.repository.*;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PayStructureAdminService {

    private final RegistrationFormRepository formRepository;
    private final RegistrationFormVersionRepository versionRepository;
    private final RegistrationSubOperationRepository subOperationRepository;
    private final RegistrationFeeRepository feeRepository;
    private final RegistrationMerchandiseRepository merchandiseRepository;
    private final RegistrationTaxConfigRepository taxConfigRepository;
    private final IntakeTrackingService trackingService;

    // --- Sub-Operations ---

    @Transactional(readOnly = true)
    public List<SubOperationDto> listSubOperations(UUID orgId, UUID formId, UUID versionId) {
        requireVersion(orgId, formId, versionId);
        return subOperationRepository.findByFormVersionIdOrderBySortOrderAsc(versionId)
                .stream()
                .map(this::toSubOpDto)
                .toList();
    }

    @Transactional
    public SubOperationDto createSubOperation(UUID orgId, UUID formId, UUID versionId, AdminSubOperationRequestDto req) {
        RegistrationFormVersion version = requireVersion(orgId, formId, versionId);
        boolean isDefault = Boolean.TRUE.equals(req.getIsDefault());
        if (isDefault) {
            clearDefaultSubOp(versionId);
        }

        RegistrationSubOperation entity = RegistrationSubOperation.builder()
                .formVersion(version)
                .name(req.getName().trim())
                .description(req.getDescription())
                .isDefault(isDefault)
                .sortOrder(req.getSortOrder() != null ? req.getSortOrder() : 0)
                .payStructureType(req.getPayStructureType())
                .flatFeeCents(nonNeg(req.getFlatFeeCents()))
                .perEventFeeCents(nonNeg(req.getPerEventFeeCents()))
                .firstEventFeeCents(nonNeg(req.getFirstEventFeeCents()))
                .additionalEventFeeCents(nonNeg(req.getAdditionalEventFeeCents()))
                .build();

        SubOperationDto dto = toSubOpDto(subOperationRepository.save(entity));
        trackingService.recordAdminEvent(orgId, formId, versionId, "sub_operation.created",
                "SUB_OPERATION", dto.getId().toString(), null, null, null);
        return dto;
    }

    @Transactional
    public SubOperationDto updateSubOperation(UUID orgId, UUID formId, UUID versionId, UUID subOpId, AdminSubOperationRequestDto req) {
        requireVersion(orgId, formId, versionId);
        RegistrationSubOperation entity = subOperationRepository.findById(subOpId)
                .orElseThrow(() -> new EntityNotFoundException("Sub-operation not found: " + subOpId));
        if (!entity.getFormVersion().getId().equals(versionId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sub-operation does not belong to form version");
        }

        boolean isDefault = req.getIsDefault() != null ? req.getIsDefault() : Boolean.TRUE.equals(entity.getIsDefault());
        if (isDefault && !Boolean.TRUE.equals(entity.getIsDefault())) {
            clearDefaultSubOp(versionId);
        }

        entity.setName(req.getName().trim());
        entity.setDescription(req.getDescription());
        entity.setIsDefault(isDefault);
        if (req.getSortOrder() != null) {
            entity.setSortOrder(req.getSortOrder());
        }
        entity.setPayStructureType(req.getPayStructureType());
        entity.setFlatFeeCents(nonNeg(req.getFlatFeeCents()));
        entity.setPerEventFeeCents(nonNeg(req.getPerEventFeeCents()));
        entity.setFirstEventFeeCents(nonNeg(req.getFirstEventFeeCents()));
        entity.setAdditionalEventFeeCents(nonNeg(req.getAdditionalEventFeeCents()));

        SubOperationDto dto = toSubOpDto(subOperationRepository.save(entity));
        trackingService.recordAdminEvent(orgId, formId, versionId, "sub_operation.updated",
                "SUB_OPERATION", dto.getId().toString(), null, null, null);
        return dto;
    }

    @Transactional
    public void deleteSubOperation(UUID orgId, UUID formId, UUID versionId, UUID subOpId) {
        requireVersion(orgId, formId, versionId);
        RegistrationSubOperation entity = subOperationRepository.findById(subOpId)
                .orElseThrow(() -> new EntityNotFoundException("Sub-operation not found: " + subOpId));
        if (!entity.getFormVersion().getId().equals(versionId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sub-operation does not belong to form version");
        }
        subOperationRepository.delete(entity);
        trackingService.recordAdminEvent(orgId, formId, versionId, "sub_operation.deleted",
                "SUB_OPERATION", subOpId.toString(), null, null, null);
    }

    // --- Fees ---

    @Transactional(readOnly = true)
    public List<RegistrationFeeDto> listFees(UUID orgId, UUID formId, UUID versionId) {
        requireVersion(orgId, formId, versionId);
        return feeRepository.findByFormVersionIdOrderBySortOrderAsc(versionId)
                .stream()
                .map(this::toFeeDto)
                .toList();
    }

    @Transactional
    public RegistrationFeeDto createFee(UUID orgId, UUID formId, UUID versionId, AdminFeeRequestDto req) {
        RegistrationFormVersion version = requireVersion(orgId, formId, versionId);
        RegistrationSubOperation subOp = resolveOptionalSubOp(versionId, req.getSubOperationId());

        RegistrationFee entity = RegistrationFee.builder()
                .formVersion(version)
                .subOperation(subOp)
                .name(req.getName().trim())
                .description(req.getDescription())
                .feeType(req.getFeeType())
                .amountCents(nonNeg(req.getAmountCents()))
                .percentageBps(nonNeg(req.getPercentageBps()))
                .applyScope(req.getApplyScope() != null ? req.getApplyScope() : FeeApplyScope.PER_ORDER)
                .isActive(req.getIsActive() != null ? req.getIsActive() : true)
                .sortOrder(req.getSortOrder() != null ? req.getSortOrder() : 0)
                .build();

        RegistrationFeeDto dto = toFeeDto(feeRepository.save(entity));
        trackingService.recordAdminEvent(orgId, formId, versionId, "fee.created",
                "FEE", dto.getId().toString(), null, null, null);
        return dto;
    }

    @Transactional
    public RegistrationFeeDto updateFee(UUID orgId, UUID formId, UUID versionId, UUID feeId, AdminFeeRequestDto req) {
        requireVersion(orgId, formId, versionId);
        RegistrationFee entity = feeRepository.findById(feeId)
                .orElseThrow(() -> new EntityNotFoundException("Fee not found: " + feeId));
        if (!entity.getFormVersion().getId().equals(versionId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Fee does not belong to form version");
        }

        RegistrationSubOperation subOp = resolveOptionalSubOp(versionId, req.getSubOperationId());
        entity.setSubOperation(subOp);
        entity.setName(req.getName().trim());
        entity.setDescription(req.getDescription());
        entity.setFeeType(req.getFeeType());
        entity.setAmountCents(nonNeg(req.getAmountCents()));
        entity.setPercentageBps(nonNeg(req.getPercentageBps()));
        if (req.getApplyScope() != null) {
            entity.setApplyScope(req.getApplyScope());
        }
        if (req.getIsActive() != null) {
            entity.setIsActive(req.getIsActive());
        }
        if (req.getSortOrder() != null) {
            entity.setSortOrder(req.getSortOrder());
        }

        RegistrationFeeDto dto = toFeeDto(feeRepository.save(entity));
        trackingService.recordAdminEvent(orgId, formId, versionId, "fee.updated",
                "FEE", dto.getId().toString(), null, null, null);
        return dto;
    }

    @Transactional
    public void deleteFee(UUID orgId, UUID formId, UUID versionId, UUID feeId) {
        requireVersion(orgId, formId, versionId);
        RegistrationFee entity = feeRepository.findById(feeId)
                .orElseThrow(() -> new EntityNotFoundException("Fee not found: " + feeId));
        if (!entity.getFormVersion().getId().equals(versionId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Fee does not belong to form version");
        }
        feeRepository.delete(entity);
        trackingService.recordAdminEvent(orgId, formId, versionId, "fee.deleted",
                "FEE", feeId.toString(), null, null, null);
    }

    // --- Merchandise ---

    @Transactional(readOnly = true)
    public List<RegistrationMerchandiseDto> listMerchandise(UUID orgId, UUID formId, UUID versionId) {
        requireVersion(orgId, formId, versionId);
        return merchandiseRepository.findByFormVersionIdOrderBySortOrderAsc(versionId)
                .stream()
                .map(this::toMerchandiseDto)
                .toList();
    }

    @Transactional
    public RegistrationMerchandiseDto createMerchandise(UUID orgId, UUID formId, UUID versionId, AdminMerchandiseRequestDto req) {
        RegistrationFormVersion version = requireVersion(orgId, formId, versionId);
        RegistrationSubOperation subOp = resolveOptionalSubOp(versionId, req.getSubOperationId());

        RegistrationMerchandise entity = RegistrationMerchandise.builder()
                .formVersion(version)
                .subOperation(subOp)
                .name(req.getName().trim())
                .description(req.getDescription())
                .priceCents(nonNeg(req.getPriceCents()))
                .imageUrl(req.getImageUrl())
                .variantsJson(req.getVariantsJson() != null ? req.getVariantsJson() : JsonNodeFactory.instance.arrayNode())
                .maxQuantityPerOrder(req.getMaxQuantityPerOrder())
                .isTaxable(req.getIsTaxable() != null ? req.getIsTaxable() : true)
                .isActive(req.getIsActive() != null ? req.getIsActive() : true)
                .sortOrder(req.getSortOrder() != null ? req.getSortOrder() : 0)
                .build();

        RegistrationMerchandiseDto dto = toMerchandiseDto(merchandiseRepository.save(entity));
        trackingService.recordAdminEvent(orgId, formId, versionId, "merchandise.created",
                "MERCHANDISE", dto.getId().toString(), null, null, null);
        return dto;
    }

    @Transactional
    public RegistrationMerchandiseDto updateMerchandise(UUID orgId, UUID formId, UUID versionId, UUID merchId, AdminMerchandiseRequestDto req) {
        requireVersion(orgId, formId, versionId);
        RegistrationMerchandise entity = merchandiseRepository.findById(merchId)
                .orElseThrow(() -> new EntityNotFoundException("Merchandise not found: " + merchId));
        if (!entity.getFormVersion().getId().equals(versionId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Merchandise does not belong to form version");
        }

        RegistrationSubOperation subOp = resolveOptionalSubOp(versionId, req.getSubOperationId());
        entity.setSubOperation(subOp);
        entity.setName(req.getName().trim());
        entity.setDescription(req.getDescription());
        entity.setPriceCents(nonNeg(req.getPriceCents()));
        entity.setImageUrl(req.getImageUrl());
        if (req.getVariantsJson() != null) {
            entity.setVariantsJson(req.getVariantsJson());
        }
        entity.setMaxQuantityPerOrder(req.getMaxQuantityPerOrder());
        if (req.getIsTaxable() != null) {
            entity.setIsTaxable(req.getIsTaxable());
        }
        if (req.getIsActive() != null) {
            entity.setIsActive(req.getIsActive());
        }
        if (req.getSortOrder() != null) {
            entity.setSortOrder(req.getSortOrder());
        }

        RegistrationMerchandiseDto dto = toMerchandiseDto(merchandiseRepository.save(entity));
        trackingService.recordAdminEvent(orgId, formId, versionId, "merchandise.updated",
                "MERCHANDISE", dto.getId().toString(), null, null, null);
        return dto;
    }

    @Transactional
    public void deleteMerchandise(UUID orgId, UUID formId, UUID versionId, UUID merchId) {
        requireVersion(orgId, formId, versionId);
        RegistrationMerchandise entity = merchandiseRepository.findById(merchId)
                .orElseThrow(() -> new EntityNotFoundException("Merchandise not found: " + merchId));
        if (!entity.getFormVersion().getId().equals(versionId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Merchandise does not belong to form version");
        }
        merchandiseRepository.delete(entity);
        trackingService.recordAdminEvent(orgId, formId, versionId, "merchandise.deleted",
                "MERCHANDISE", merchId.toString(), null, null, null);
    }

    // --- Tax Config ---

    @Transactional(readOnly = true)
    public RegistrationTaxConfigDto getTaxConfig(UUID orgId, UUID formId, UUID versionId) {
        requireVersion(orgId, formId, versionId);
        return taxConfigRepository.findByFormVersionId(versionId)
                .map(this::toTaxConfigDto)
                .orElseGet(() -> RegistrationTaxConfigDto.builder()
                        .formVersionId(versionId)
                        .eventsTaxEnabled(false)
                        .eventsTaxBps(0)
                        .merchTaxEnabled(false)
                        .merchTaxBps(0)
                        .build());
    }

    @Transactional
    public RegistrationTaxConfigDto upsertTaxConfig(UUID orgId, UUID formId, UUID versionId, AdminTaxConfigRequestDto req) {
        RegistrationFormVersion version = requireVersion(orgId, formId, versionId);
        RegistrationTaxConfig entity = taxConfigRepository.findByFormVersionId(versionId)
                .orElseGet(() -> RegistrationTaxConfig.builder().formVersion(version).build());

        if (req.getEventsTaxEnabled() != null) {
            entity.setEventsTaxEnabled(req.getEventsTaxEnabled());
        }
        if (req.getEventsTaxBps() != null) {
            entity.setEventsTaxBps(nonNeg(req.getEventsTaxBps()));
        }
        entity.setEventsTaxLabel(req.getEventsTaxLabel());
        if (req.getMerchTaxEnabled() != null) {
            entity.setMerchTaxEnabled(req.getMerchTaxEnabled());
        }
        if (req.getMerchTaxBps() != null) {
            entity.setMerchTaxBps(nonNeg(req.getMerchTaxBps()));
        }
        entity.setMerchTaxLabel(req.getMerchTaxLabel());

        RegistrationTaxConfigDto dto = toTaxConfigDto(taxConfigRepository.save(entity));
        trackingService.recordAdminEvent(orgId, formId, versionId, "tax_config.updated",
                "TAX_CONFIG", dto.getId() != null ? dto.getId().toString() : versionId.toString(), null, null, null);
        return dto;
    }

    // --- Public Mapper Helpers ---

    public SubOperationDto toSubOpDto(RegistrationSubOperation e) {
        return SubOperationDto.builder()
                .id(e.getId())
                .formVersionId(e.getFormVersion().getId())
                .name(e.getName())
                .description(e.getDescription())
                .isDefault(e.getIsDefault())
                .sortOrder(e.getSortOrder())
                .payStructureType(e.getPayStructureType())
                .flatFeeCents(e.getFlatFeeCents())
                .perEventFeeCents(e.getPerEventFeeCents())
                .firstEventFeeCents(e.getFirstEventFeeCents())
                .additionalEventFeeCents(e.getAdditionalEventFeeCents())
                .createdAt(e.getCreatedAt())
                .updatedAt(e.getUpdatedAt())
                .build();
    }

    public RegistrationFeeDto toFeeDto(RegistrationFee e) {
        return RegistrationFeeDto.builder()
                .id(e.getId())
                .formVersionId(e.getFormVersion().getId())
                .subOperationId(e.getSubOperation() != null ? e.getSubOperation().getId() : null)
                .name(e.getName())
                .description(e.getDescription())
                .feeType(e.getFeeType())
                .amountCents(e.getAmountCents())
                .percentageBps(e.getPercentageBps())
                .applyScope(e.getApplyScope())
                .isActive(e.getIsActive())
                .sortOrder(e.getSortOrder())
                .build();
    }

    public RegistrationMerchandiseDto toMerchandiseDto(RegistrationMerchandise e) {
        return RegistrationMerchandiseDto.builder()
                .id(e.getId())
                .formVersionId(e.getFormVersion().getId())
                .subOperationId(e.getSubOperation() != null ? e.getSubOperation().getId() : null)
                .name(e.getName())
                .description(e.getDescription())
                .priceCents(e.getPriceCents())
                .imageUrl(e.getImageUrl())
                .variantsJson(e.getVariantsJson())
                .maxQuantityPerOrder(e.getMaxQuantityPerOrder())
                .isTaxable(e.getIsTaxable())
                .isActive(e.getIsActive())
                .sortOrder(e.getSortOrder())
                .build();
    }

    public RegistrationTaxConfigDto toTaxConfigDto(RegistrationTaxConfig e) {
        return RegistrationTaxConfigDto.builder()
                .id(e.getId())
                .formVersionId(e.getFormVersion().getId())
                .eventsTaxEnabled(e.getEventsTaxEnabled())
                .eventsTaxBps(e.getEventsTaxBps())
                .eventsTaxLabel(e.getEventsTaxLabel())
                .merchTaxEnabled(e.getMerchTaxEnabled())
                .merchTaxBps(e.getMerchTaxBps())
                .merchTaxLabel(e.getMerchTaxLabel())
                .build();
    }

    private RegistrationFormVersion requireVersion(UUID orgId, UUID formId, UUID versionId) {
        RegistrationForm form = formRepository.findById(formId)
                .orElseThrow(() -> new EntityNotFoundException("Form not found: " + formId));
        if (!form.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Form belongs to another organization");
        }
        RegistrationFormVersion version = versionRepository.findById(versionId)
                .orElseThrow(() -> new EntityNotFoundException("Form version not found: " + versionId));
        if (!version.getForm().getId().equals(formId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Form version does not belong to form");
        }
        return version;
    }

    private RegistrationSubOperation resolveOptionalSubOp(UUID versionId, UUID subOperationId) {
        if (subOperationId == null) {
            return null;
        }
        RegistrationSubOperation subOp = subOperationRepository.findById(subOperationId)
                .orElseThrow(() -> new EntityNotFoundException("Sub-operation not found: " + subOperationId));
        if (!subOp.getFormVersion().getId().equals(versionId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sub-operation does not belong to form version");
        }
        return subOp;
    }

    private void clearDefaultSubOp(UUID versionId) {
        subOperationRepository.findByFormVersionIdAndIsDefaultTrue(versionId).ifPresent(existing -> {
            existing.setIsDefault(false);
            subOperationRepository.save(existing);
        });
    }

    private int nonNeg(Integer val) {
        return val == null ? 0 : Math.max(0, val);
    }
}
