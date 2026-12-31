package com.kahua.assets.service;

import com.kahua.assets.dto.CreditReportDto;
import com.kahua.assets.dto.CreditReportPatchDto;
import com.kahua.assets.entity.CreditReport;
import com.kahua.assets.entity.Gate;
import com.kahua.assets.entity.Operation;
import com.kahua.assets.entity.Shift;
import com.kahua.assets.entity.Person;
import com.kahua.assets.entity.PersonSticker;
import com.kahua.assets.entity.CreditReportHistory;
import com.kahua.assets.repository.CreditReportHistoryRepository;
import com.kahua.assets.repository.CreditReportRepository;
import com.kahua.assets.repository.CreditReportSpecification;
import com.kahua.assets.repository.GateRepository;
import com.kahua.assets.repository.OperationRepository;
import com.kahua.assets.repository.ShiftRepository;
import com.kahua.assets.repository.PersonRepository;
import com.kahua.assets.repository.PersonStickerRepository;
import com.kahua.assets.tracker.AssetTrackerEmitter;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CreditReportService {

    private final CreditReportRepository creditReportRepository;
    private final CreditReportHistoryRepository creditReportHistoryRepository;
    private final OperationRepository operationRepository;
    private final ShiftRepository shiftRepository;
    private final GateRepository gateRepository;
    private final PersonRepository personRepository;
    private final PersonStickerRepository personStickerRepository;
    private final AssetTrackerEmitter assetTrackerEmitter;

    private Person resolvePerson(UUID personOrStickerId) {
        if (personOrStickerId == null) {
            return null;
        }
        return personRepository.findById(personOrStickerId)
                .or(() -> personStickerRepository.findById(personOrStickerId).map(PersonSticker::getPerson))
                .orElseThrow(() -> new EntityNotFoundException("Person or PersonSticker not found with id: " + personOrStickerId));
    }

    @Transactional
    public CreditReport createCreditReport(CreditReportDto dto) {
        CreditReport creditReport = new CreditReport();
        creditReport.setTotalAmount(dto.getTotalAmount());
        creditReport.setDeviceId(dto.getDeviceId());
        creditReport.setProcessId(dto.getProcessId());

        if (dto.getOperationId() != null) {
            Operation operation = operationRepository.findById(dto.getOperationId())
                    .orElseThrow(() -> new EntityNotFoundException("Operation not found with id: " + dto.getOperationId()));
            creditReport.setOperation(operation);
        }
        if (dto.getShiftId() != null) {
            Shift shift = shiftRepository.findById(dto.getShiftId())
                    .orElseThrow(() -> new EntityNotFoundException("Shift not found with id: " + dto.getShiftId()));
            creditReport.setShift(shift);
        }
        if (dto.getGateId() != null) {
            Gate gate = gateRepository.findById(dto.getGateId())
                    .orElseThrow(() -> new EntityNotFoundException("Gate not found with id: " + dto.getGateId()));
            creditReport.setGate(gate);
        }
        UUID targetPersonId = dto.getPersonStickerId();
        if (targetPersonId != null) {
            creditReport.setPerson(resolvePerson(targetPersonId));
        }

        String currentUser = "System";
        creditReport.setCreatedBy(currentUser);

        CreditReport saved = creditReportRepository.save(creditReport);
        saveCreditReportHistory(saved);
        if (assetTrackerEmitter != null) {
            assetTrackerEmitter.emitCreditReportSubmitted(saved);
        }
        return saved;
    }

    @Transactional
    public CreditReport updateCreditReport(UUID creditReportId, CreditReportPatchDto dto) {
        CreditReport creditReport = creditReportRepository.findById(creditReportId)
                .orElseThrow(() -> new EntityNotFoundException("CreditReport not found with id: " + creditReportId));
        Map<String, Object> beforeSnapshot = new LinkedHashMap<>();
        beforeSnapshot.put("totalAmount", creditReport.getTotalAmount());
        if (creditReport.getDeviceId() != null) beforeSnapshot.put("deviceId", creditReport.getDeviceId());

        if (dto.isDirty("totalAmount")) creditReport.setTotalAmount(dto.getTotalAmount());
        if (dto.isDirty("deviceId")) creditReport.setDeviceId(dto.getDeviceId());
        if (dto.isDirty("processId")) creditReport.setProcessId(dto.getProcessId());

        if (dto.isDirty("operationId")) {
            if (dto.getOperationId() == null) {
                creditReport.setOperation(null);
            } else {
                Operation operation = operationRepository.findById(dto.getOperationId())
                        .orElseThrow(() -> new EntityNotFoundException("Operation not found with id: " + dto.getOperationId()));
                creditReport.setOperation(operation);
            }
        }
        if (dto.isDirty("shiftId")) {
            if (dto.getShiftId() == null) {
                creditReport.setShift(null);
            } else {
                Shift shift = shiftRepository.findById(dto.getShiftId())
                        .orElseThrow(() -> new EntityNotFoundException("Shift not found with id: " + dto.getShiftId()));
                creditReport.setShift(shift);
            }
        }
        if (dto.isDirty("gateId")) {
            if (dto.getGateId() == null) {
                creditReport.setGate(null);
            } else {
                Gate gate = gateRepository.findById(dto.getGateId())
                        .orElseThrow(() -> new EntityNotFoundException("Gate not found with id: " + dto.getGateId()));
                creditReport.setGate(gate);
            }
        }
        if (dto.isDirty("personStickerId")) {
            if (dto.getPersonStickerId() == null) {
                creditReport.setPerson(null);
            } else {
                creditReport.setPerson(resolvePerson(dto.getPersonStickerId()));
            }
        }

        String currentUser = "System";
        creditReport.setUpdatedBy(currentUser);

        CreditReport saved = creditReportRepository.save(creditReport);
        saveCreditReportHistory(saved);
        if (assetTrackerEmitter != null) {
            List<String> changedFields = new ArrayList<>();
            for (String field : List.of("totalAmount", "deviceId", "processId", "operationId", "shiftId", "gateId", "personStickerId")) {
                if (dto.isDirty(field)) {
                    changedFields.add(field);
                }
            }
            Map<String, Object> afterSnapshot = new LinkedHashMap<>();
            afterSnapshot.put("totalAmount", saved.getTotalAmount());
            if (saved.getDeviceId() != null) afterSnapshot.put("deviceId", saved.getDeviceId());
            assetTrackerEmitter.emitCreditReportUpdated(saved, changedFields, beforeSnapshot, afterSnapshot, UUID.randomUUID().toString());
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public List<CreditReport> searchCreditReports(
            UUID creditReportId, BigDecimal totalAmount, UUID operationId, UUID shiftId,
            UUID gateId, String deviceId, UUID processId, UUID personStickerId, String createdBy,
            Instant createdAt, String updatedBy, Instant updatedAt) {
        return searchCreditReports(
                creditReportId, totalAmount, operationId, null, shiftId,
                gateId, deviceId, processId, personStickerId, createdBy,
                createdAt, updatedBy, updatedAt);
    }

    @Transactional(readOnly = true)
    public List<CreditReport> searchCreditReports(
            UUID creditReportId, BigDecimal totalAmount, UUID operationId, UUID orgId, UUID shiftId,
            UUID gateId, String deviceId, UUID processId, UUID personStickerId, String createdBy,
            Instant createdAt, String updatedBy, Instant updatedAt) {
        Specification<CreditReport> spec = CreditReportSpecification.search(
                creditReportId, totalAmount, operationId, orgId, shiftId, gateId,
                deviceId, processId, personStickerId, createdBy, createdAt, updatedBy, updatedAt);
        return creditReportRepository.findAll(spec);
    }

    private void saveCreditReportHistory(CreditReport creditReport) {
        CreditReportHistory history = new CreditReportHistory();
        history.setCreditReportId(creditReport.getCreditReportId());
        history.setTotalAmount(creditReport.getTotalAmount());
        history.setOperation(creditReport.getOperation());
        history.setShift(creditReport.getShift());
        history.setGate(creditReport.getGate());
        history.setDeviceId(creditReport.getDeviceId());
        history.setProcessId(creditReport.getProcessId());
        history.setCreatedBy(creditReport.getUpdatedBy() != null ? creditReport.getUpdatedBy() : creditReport.getCreatedBy());
        creditReportHistoryRepository.save(history);
    }
}