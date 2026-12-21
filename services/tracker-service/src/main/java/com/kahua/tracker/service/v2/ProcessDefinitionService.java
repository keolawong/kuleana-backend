package com.kahua.tracker.service.v2;

import com.kahua.tracker.dto.v2.ProcessV2Dtos.*;
import com.kahua.tracker.entity.v2.ProcessDefinition;
import com.kahua.tracker.entity.v2.ProcessStepDefinition;
import com.kahua.tracker.entity.v2.ProcessStepEdge;
import com.kahua.tracker.repository.v2.ProcessDefinitionRepository;
import com.kahua.tracker.repository.v2.ProcessStepDefinitionRepository;
import com.kahua.tracker.repository.v2.ProcessStepEdgeRepository;
import com.kahua.tracker.util.UuidV7;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ProcessDefinitionService {

    private final ProcessDefinitionRepository definitionRepository;
    private final ProcessStepDefinitionRepository stepDefinitionRepository;
    private final ProcessStepEdgeRepository stepEdgeRepository;
    private final AuditLedgerService auditLedgerService;

    /**
     * Publishes an immutable new version (v+1) of a process definition.
     * Existing versions are never mutated in place so historical process instances remain reproducible.
     */
    @Transactional
    public ProcessDefinitionResponse createNewVersion(
            UUID orgId, String actorId, List<String> actorRoles, CreateProcessDefinitionRequest request
    ) {
        boolean isGlobal = Boolean.TRUE.equals(request.global());
        UUID effectiveOrgId = isGlobal ? null : orgId;
        int nextVersion = (isGlobal
                ? definitionRepository.findMaxGlobalVersion(request.code())
                : definitionRepository.findMaxVersion(orgId, request.code())) + 1;
        OffsetDateTime now = OffsetDateTime.now();
        UUID defId = UuidV7.generate();

        ProcessDefinition def = ProcessDefinition.builder()
                .id(defId)
                .orgId(effectiveOrgId)
                .applicationId(request.applicationId())
                .code(request.code().trim())
                .version(nextVersion)
                .status("PUBLISHED")
                .defaultSlaSeconds(request.defaultSlaSeconds())
                .schemaJsonb(request.schema())
                .createdBy(actorId)
                .createdAt(now)
                .build();
        definitionRepository.save(def);

        Map<String, UUID> stepKeyToId = new LinkedHashMap<>();
        List<ProcessStepDefinition> savedSteps = new ArrayList<>();
        if (request.steps() != null) {
            for (StepDefRequest sr : request.steps()) {
                UUID stepId = UuidV7.generate();
                ProcessStepDefinition step = ProcessStepDefinition.builder()
                        .id(stepId)
                        .processDefId(defId)
                        .stepKey(sr.stepKey().trim())
                        .name(sr.name().trim())
                        .stepType(sr.stepType().trim().toUpperCase())
                        .seqHint(sr.seqHint())
                        .slaSeconds(sr.slaSeconds())
                        .configJsonb(sr.config())
                        .build();
                savedSteps.add(stepDefinitionRepository.save(step));
                stepKeyToId.put(step.getStepKey(), stepId);
            }
        }

        List<ProcessStepEdge> savedEdges = new ArrayList<>();
        if (request.edges() != null) {
            for (EdgeDefRequest er : request.edges()) {
                UUID fromId = stepKeyToId.get(er.fromStepKey().trim());
                UUID toId = stepKeyToId.get(er.toStepKey().trim());
                if (fromId == null || toId == null) {
                    throw new IllegalArgumentException(
                            "Edge references unknown step key: " + er.fromStepKey() + " -> " + er.toStepKey());
                }
                ProcessStepEdge edge = ProcessStepEdge.builder()
                        .id(UuidV7.generate())
                        .processDefId(defId)
                        .fromStepId(fromId)
                        .toStepId(toId)
                        .edgeType(er.edgeType().trim().toUpperCase())
                        .conditionExpr(er.conditionExpr())
                        .build();
                savedEdges.add(stepEdgeRepository.save(edge));
            }
        }

        auditLedgerService.recordEvent(
                orgId, actorId, "USER", actorRoles,
                isGlobal ? "GLOBAL_DEFINITION_PUBLISHED" : "DEFINITION_PUBLISHED",
                "process_definition", defId.toString(),
                null, null, null, null,
                null, null, isGlobal ? "GLOBAL_VERSION_PUBLISH" : "VERSION_PUBLISH", null, "ALLOWED",
                null, null
        );

        return toResponse(def, savedSteps, savedEdges);
    }

    @Transactional(readOnly = true)
    public List<ProcessDefinitionResponse> listByOrg(UUID orgId) {
        return definitionRepository.findVisibleByOrgId(orgId).stream()
                .map(d -> toResponse(d,
                        stepDefinitionRepository.findByProcessDefIdOrderBySeqHintAsc(d.getId()),
                        stepEdgeRepository.findByProcessDefId(d.getId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public ProcessDefinitionResponse getById(UUID orgId, UUID id) {
        ProcessDefinition d = definitionRepository.findVisibleByIdAndOrgId(id, orgId)
                .orElseThrow(() -> new EntityNotFoundException("Process definition not found: " + id));
        return toResponse(d,
                stepDefinitionRepository.findByProcessDefIdOrderBySeqHintAsc(d.getId()),
                stepEdgeRepository.findByProcessDefId(d.getId()));
    }

    private ProcessDefinitionResponse toResponse(
            ProcessDefinition d, List<ProcessStepDefinition> steps, List<ProcessStepEdge> edges
    ) {
        return new ProcessDefinitionResponse(
                d.getId(), d.getOrgId(), d.getOrgId() == null, d.getApplicationId(), d.getCode(), d.getVersion(),
                d.getStatus(), d.getDefaultSlaSeconds(), d.getSchemaJsonb(), d.getCreatedBy(), d.getCreatedAt(),
                steps.stream().map(s -> new StepDefResponse(
                        s.getId(), s.getStepKey(), s.getName(), s.getStepType(),
                        s.getSeqHint(), s.getSlaSeconds(), s.getConfigJsonb())).toList(),
                edges.stream().map(e -> new EdgeDefResponse(
                        e.getId(), e.getFromStepId(), e.getToStepId(), e.getEdgeType(), e.getConditionExpr())).toList()
        );
    }
}
