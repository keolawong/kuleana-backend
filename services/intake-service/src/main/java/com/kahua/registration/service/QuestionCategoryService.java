package com.kahua.registration.service;

import tools.jackson.databind.JsonNode;
import com.kahua.registration.dto.QuestionCategoryDto;
import com.kahua.registration.dto.QuestionCategoryRequestDto;
import com.kahua.registration.entity.QuestionCategory;
import com.kahua.registration.entity.RegistrationFormVersion;
import com.kahua.registration.repository.QuestionCategoryRepository;
import com.kahua.registration.repository.RegistrationFormVersionRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class QuestionCategoryService {

    private record DefaultCategory(String code, String label) {}

    private static final List<DefaultCategory> DEFAULT_CATEGORIES = List.of(
            new DefaultCategory("FIRST_NAME", "First Name"),
            new DefaultCategory("LAST_NAME", "Last Name"),
            new DefaultCategory("EMAIL", "Email Address"),
            new DefaultCategory("CELL_PHONE_NUMBER", "Cell Phone Number"),
            new DefaultCategory("DATE_OF_BIRTH", "Date of Birth"),
            new DefaultCategory("ADDRESS_LINE_1", "Address Line 1"),
            new DefaultCategory("ADDRESS_LINE_2", "Address Line 2"),
            new DefaultCategory("CITY", "City"),
            new DefaultCategory("STATE", "State / Province"),
            new DefaultCategory("POSTAL_CODE", "Postal / ZIP Code"),
            new DefaultCategory("EMERGENCY_CONTACT_NAME", "Emergency Contact Name"),
            new DefaultCategory("EMERGENCY_CONTACT_PHONE", "Emergency Contact Phone")
    );

    private final QuestionCategoryRepository categoryRepository;
    private final RegistrationFormVersionRepository formVersionRepository;
    private final IntakeTrackingService trackingService;

    @Transactional
    public List<QuestionCategoryDto> listCategories(UUID orgId, boolean includeArchived) {
        if (categoryRepository.countByOrgId(orgId) == 0) {
            seedDefaultCategories(orgId);
        }
        List<QuestionCategory> categories = includeArchived
                ? categoryRepository.findByOrgIdOrderBySortOrderAscLabelAsc(orgId)
                : categoryRepository.findByOrgIdAndIsActiveTrueOrderBySortOrderAscLabelAsc(orgId);
        return categories.stream().map(this::toDto).toList();
    }

    @Transactional
    public QuestionCategoryDto createCategory(UUID orgId, QuestionCategoryRequestDto req) {
        if (req == null || req.getLabel() == null || req.getLabel().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Category label is required");
        }
        String rawCode = (req.getCode() != null && !req.getCode().isBlank()) ? req.getCode() : req.getLabel();
        String normalizedCode = normalizeCode(rawCode);

        if (categoryRepository.findByOrgIdAndCodeIgnoreCase(orgId, normalizedCode).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Question category code already exists: " + normalizedCode);
        }

        QuestionCategory category = QuestionCategory.builder()
                .orgId(orgId)
                .code(normalizedCode)
                .label(req.getLabel().trim())
                .description(req.getDescription())
                .sortOrder(req.getSortOrder() != null ? req.getSortOrder() : 0)
                .isActive(req.getIsActive() != null ? req.getIsActive() : true)
                .build();

        QuestionCategory saved = categoryRepository.save(category);
        trackingService.recordAdminEvent(orgId, null, null, "question_category.created",
                "QUESTION_CATEGORY", saved.getId().toString(), null, null, null);
        return toDto(saved);
    }

    @Transactional
    public QuestionCategoryDto updateCategory(UUID orgId, UUID categoryId, QuestionCategoryRequestDto req) {
        QuestionCategory category = requireCategoryForOrg(orgId, categoryId);
        Boolean wasActive = category.getIsActive();

        if (req.getLabel() != null) {
            if (req.getLabel().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Category label cannot be blank");
            }
            category.setLabel(req.getLabel().trim());
        }
        if (req.getDescription() != null) {
            category.setDescription(req.getDescription());
        }
        if (req.getSortOrder() != null) {
            category.setSortOrder(req.getSortOrder());
        }
        if (req.getIsActive() != null) {
            category.setIsActive(req.getIsActive());
        }

        QuestionCategory saved = categoryRepository.save(category);
        String eventType = "question_category.updated";
        if (Boolean.TRUE.equals(wasActive) && Boolean.FALSE.equals(saved.getIsActive())) {
            eventType = "question_category.archived";
        } else if (Boolean.FALSE.equals(wasActive) && Boolean.TRUE.equals(saved.getIsActive())) {
            eventType = "question_category.restored";
        }
        trackingService.recordAdminEvent(orgId, null, null, eventType,
                "QUESTION_CATEGORY", saved.getId().toString(), null, null, null);
        return toDto(saved);
    }

    @Transactional
    public Optional<QuestionCategoryDto> deleteOrArchiveCategory(UUID orgId, UUID categoryId) {
        QuestionCategory category = requireCategoryForOrg(orgId, categoryId);

        if (Boolean.TRUE.equals(category.getIsActive()) && isCategoryReferencedInOrgForms(orgId, category.getCode())) {
            category.setIsActive(false);
            QuestionCategory archived = categoryRepository.save(category);
            trackingService.recordAdminEvent(orgId, null, null, "question_category.archived",
                    "QUESTION_CATEGORY", archived.getId().toString(), null, null, null);
            return Optional.of(toDto(archived));
        }

        categoryRepository.delete(category);
        trackingService.recordAdminEvent(orgId, null, null, "question_category.deleted",
                "QUESTION_CATEGORY", categoryId.toString(), null, null, null);
        return Optional.empty();
    }

    private void seedDefaultCategories(UUID orgId) {
        List<QuestionCategory> defaults = new ArrayList<>(DEFAULT_CATEGORIES.size());
        int sortOrder = 10;
        for (DefaultCategory def : DEFAULT_CATEGORIES) {
            defaults.add(QuestionCategory.builder()
                    .orgId(orgId)
                    .code(def.code())
                    .label(def.label())
                    .sortOrder(sortOrder)
                    .isActive(true)
                    .build());
            sortOrder += 10;
        }
        categoryRepository.saveAll(defaults);
    }

    private QuestionCategory requireCategoryForOrg(UUID orgId, UUID categoryId) {
        QuestionCategory category = categoryRepository.findById(categoryId)
                .orElseThrow(() -> new EntityNotFoundException("Question category not found: " + categoryId));
        if (!category.getOrgId().equals(orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Question category belongs to another organization");
        }
        return category;
    }

    private boolean isCategoryReferencedInOrgForms(UUID orgId, String code) {
        List<RegistrationFormVersion> versions = formVersionRepository.findByFormOrgId(orgId);
        for (RegistrationFormVersion version : versions) {
            JsonNode schema = version.getSchemaJson();
            if (schema == null || !schema.isObject()) {
                continue;
            }
            JsonNode fields = schema.get("fields");
            if (fields == null || !fields.isArray()) {
                continue;
            }
            for (JsonNode field : fields) {
                String fieldCategory = field.path("category").asText("").trim();
                if (!fieldCategory.isEmpty() && fieldCategory.equalsIgnoreCase(code)) {
                    return true;
                }
            }
        }
        return false;
    }

    private String normalizeCode(String raw) {
        String normalized = raw.trim()
                .toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (normalized.length() > 64) {
            normalized = normalized.substring(0, 64).replaceAll("_+$", "");
        }
        if (normalized.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Question category code cannot be empty");
        }
        return normalized;
    }

    private QuestionCategoryDto toDto(QuestionCategory category) {
        return QuestionCategoryDto.builder()
                .id(category.getId())
                .orgId(category.getOrgId())
                .code(category.getCode())
                .label(category.getLabel())
                .description(category.getDescription())
                .sortOrder(category.getSortOrder())
                .isActive(category.getIsActive())
                .createdAtUtc(category.getCreatedAtUtc())
                .updatedAtUtc(category.getUpdatedAtUtc())
                .build();
    }
}
