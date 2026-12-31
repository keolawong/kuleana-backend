package com.kahua.assets.service;

import com.kahua.assets.dto.GateCaptainDto;
import com.kahua.assets.dto.GateCaptainPatchDto;
import com.kahua.assets.entity.Gate;
import com.kahua.assets.entity.GateCaptain;
import com.kahua.assets.entity.Operation;
import com.kahua.assets.entity.Shift;
import com.kahua.assets.repository.GateCaptainRepository;
import com.kahua.assets.repository.GateCaptainSpecification;
import com.kahua.assets.repository.GateRepository;
import com.kahua.assets.repository.OperationRepository;
import com.kahua.assets.repository.ShiftRepository;
import com.kahua.assets.tracker.AssetTrackerEmitter;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class GateCaptainService {

    private final GateCaptainRepository gateCaptainRepository;
    private final GateRepository gateRepository;
    private final OperationRepository operationRepository;
    private final ShiftRepository shiftRepository;
    private final AssetTrackerEmitter assetTrackerEmitter;

    @Transactional
    public GateCaptain createGateCaptain(GateCaptainDto dto) {
        GateCaptain gateCaptain = new GateCaptain();
        gateCaptain.setCaptainName(dto.getCaptainName());

        Gate gate = gateRepository.findById(dto.getGateId())
                .orElseThrow(() -> new EntityNotFoundException("Gate not found with id: " + dto.getGateId()));
        gateCaptain.setGate(gate);

        Operation operation = operationRepository.findById(dto.getOperationId())
                .orElseThrow(() -> new EntityNotFoundException("Operation not found with id: " + dto.getOperationId()));
        gateCaptain.setOperation(operation);

        Shift shift = shiftRepository.findById(dto.getShiftId())
                .orElseThrow(() -> new EntityNotFoundException("Shift not found with id: " + dto.getShiftId()));
        gateCaptain.setShift(shift);

        String currentUser = "System";
        gateCaptain.setCreatedBy(currentUser);

        GateCaptain saved = gateCaptainRepository.save(gateCaptain);
        if (assetTrackerEmitter != null) {
            assetTrackerEmitter.auditCaptainAssigned(saved, "CREATE");
        }
        return saved;
    }

    @Transactional
    public GateCaptain updateGateCaptain(UUID gateCaptainId, GateCaptainPatchDto dto) {
        GateCaptain gateCaptain = gateCaptainRepository.findById(gateCaptainId)
                .orElseThrow(() -> new EntityNotFoundException("GateCaptain not found with id: " + gateCaptainId));

        if (dto.isDirty("captainName")) {
            gateCaptain.setCaptainName(dto.getCaptainName());
        }
        if (dto.isDirty("gateId")) {
            if (dto.getGateId() == null) {
                gateCaptain.setGate(null);
            } else {
                Gate gate = gateRepository.findById(dto.getGateId())
                        .orElseThrow(() -> new EntityNotFoundException("Gate not found with id: " + dto.getGateId()));
                gateCaptain.setGate(gate);
            }
        }
        if (dto.isDirty("operationId")) {
            if (dto.getOperationId() == null) {
                gateCaptain.setOperation(null);
            } else {
                Operation operation = operationRepository.findById(dto.getOperationId())
                        .orElseThrow(() -> new EntityNotFoundException("Operation not found with id: " + dto.getOperationId()));
                gateCaptain.setOperation(operation);
            }
        }
        if (dto.isDirty("shiftId")) {
            if (dto.getShiftId() == null) {
                gateCaptain.setShift(null);
            } else {
                Shift shift = shiftRepository.findById(dto.getShiftId())
                        .orElseThrow(() -> new EntityNotFoundException("Shift not found with id: " + dto.getShiftId()));
                gateCaptain.setShift(shift);
            }
        }

        String currentUser = "System";
        gateCaptain.setUpdatedBy(currentUser);

        GateCaptain saved = gateCaptainRepository.save(gateCaptain);
        if (assetTrackerEmitter != null) {
            assetTrackerEmitter.auditCaptainAssigned(saved, "UPDATE");
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public List<GateCaptain> searchGateCaptains(
            UUID gateCaptainId, String captainName, UUID gateId, UUID operationId, UUID shiftId, UUID orgId,
            String createdBy, Instant createdAt, String updatedBy, Instant updatedAt) {
        Specification<GateCaptain> spec = GateCaptainSpecification.search(
                gateCaptainId, captainName, gateId, operationId, shiftId, orgId,
                createdBy, createdAt, updatedBy, updatedAt);
        return gateCaptainRepository.findAll(spec);
    }
}
