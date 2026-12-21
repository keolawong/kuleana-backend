package com.kahua.tracker.service.v2;

import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditVerifyResponse;
import com.kahua.tracker.entity.v2.ControlFinding;
import com.kahua.tracker.entity.v2.ProcessHop;
import com.kahua.tracker.entity.v2.ProcessInstance;
import com.kahua.tracker.repository.v2.AuditEventRepository;
import com.kahua.tracker.repository.v2.ControlFindingRepository;
import com.kahua.tracker.repository.v2.ProcessHopRepository;
import com.kahua.tracker.repository.v2.ProcessInstanceRepository;
import com.kahua.tracker.util.UuidV7;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * ShedLock-coordinated background jobs for:
 * 1. Async per-org audit hash-chain sealing
 * 2. Detective controls (SLA breach, stalled hops, orphaned children)
 * 3. Nightly audit hash-chain integrity verification
 * 4. SSE heartbeat keepalive
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DetectiveControlsScheduler {

    private final AuditEventRepository auditEventRepository;
    private final AuditLedgerService auditLedgerService;
    private final ProcessInstanceRepository processInstanceRepository;
    private final ProcessHopRepository processHopRepository;
    private final ControlFindingRepository controlFindingRepository;
    private final DashboardAndStreamService dashboardAndStreamService;

    @Scheduled(fixedDelayString = "${tracker.audit.seal-interval-ms:5000}")
    @SchedulerLock(name = "tracker_seal_audit_chains", lockAtMostFor = "2m", lockAtLeastFor = "1s")
    public void sealAuditChains() {
        List<UUID> orgs = auditEventRepository.findOrgsWithUnsealedEvents();
        for (UUID orgId : orgs) {
            try {
                int sealed = auditLedgerService.sealPendingEventsForOrg(orgId);
                if (sealed > 0) {
                    log.info("Sealed {} audit events for org {}", sealed, orgId);
                }
            } catch (Exception e) {
                log.error("Failed sealing audit events for org {}", orgId, e);
            }
        }
    }

    @Scheduled(fixedDelayString = "${tracker.controls.scan-interval-ms:60000}")
    @SchedulerLock(name = "tracker_detective_controls_scan", lockAtMostFor = "5m", lockAtLeastFor = "10s")
    @Transactional
    public void runDetectiveControlsScan() {
        OffsetDateTime now = OffsetDateTime.now();
        int findingsCreated = 0;

        // 1. SLA-breached active processes
        for (ProcessInstance proc : processInstanceRepository.findSlaBreached(now)) {
            if (!controlFindingRepository.existsByOrgIdAndProcessIdAndHopIdAndStatus(proc.getOrgId(), proc.getId(), null, "OPEN")) {
                controlFindingRepository.save(ControlFinding.builder()
                        .id(UuidV7.generate())
                        .orgId(proc.getOrgId())
                        .processId(proc.getId())
                        .severity("HIGH")
                        .status("OPEN")
                        .ownerId(proc.getOwnerId())
                        .dueAt(now.plusHours(4))
                        .createdAt(now)
                        .build());
                findingsCreated++;
            }
        }

        // 2. Stalled hops past SLA
        for (ProcessHop hop : processHopRepository.findStalledHops(now)) {
            if (!controlFindingRepository.existsByOrgIdAndProcessIdAndHopIdAndStatus(hop.getOrgId(), hop.getProcessId(), hop.getId(), "OPEN")) {
                controlFindingRepository.save(ControlFinding.builder()
                        .id(UuidV7.generate())
                        .orgId(hop.getOrgId())
                        .processId(hop.getProcessId())
                        .hopId(hop.getId())
                        .severity("MEDIUM")
                        .status("OPEN")
                        .ownerId(hop.getHandoffTo())
                        .dueAt(now.plusHours(2))
                        .createdAt(now)
                        .build());
                findingsCreated++;
            }
        }

        // 3. Orphaned children still active under cancelled parent
        for (ProcessInstance orphan : processInstanceRepository.findOrphanedUnderCancelledParent()) {
            if (!controlFindingRepository.existsByOrgIdAndProcessIdAndHopIdAndStatus(orphan.getOrgId(), orphan.getId(), null, "OPEN")) {
                controlFindingRepository.save(ControlFinding.builder()
                        .id(UuidV7.generate())
                        .orgId(orphan.getOrgId())
                        .processId(orphan.getId())
                        .severity("CRITICAL")
                        .status("OPEN")
                        .ownerId(orphan.getOwnerId())
                        .dueAt(now.plusHours(1))
                        .createdAt(now)
                        .build());
                findingsCreated++;
            }
        }

        if (findingsCreated > 0) {
            log.info("Detective controls scan opened {} new control finding(s)", findingsCreated);
        }
    }

    @Scheduled(cron = "${tracker.audit.nightly-verify-cron:0 0 2 * * *}")
    @SchedulerLock(name = "tracker_nightly_audit_verify", lockAtMostFor = "30m", lockAtLeastFor = "1m")
    public void nightlyVerifyAuditChains() {
        List<UUID> orgs = auditEventRepository.findOrgsWithUnsealedEvents();
        for (UUID orgId : orgs) {
            AuditVerifyResponse result = auditLedgerService.verifyChain(orgId, 1L, null);
            if (!result.intact()) {
                log.error("ALERT: Audit chain integrity failure for org {} at seq {}: {}",
                        orgId, result.firstBrokenSeq(), result.detail());
                controlFindingRepository.save(ControlFinding.builder()
                        .id(UuidV7.generate())
                        .orgId(orgId)
                        .severity("CRITICAL")
                        .status("OPEN")
                        .dueAt(OffsetDateTime.now().plusHours(1))
                        .createdAt(OffsetDateTime.now())
                        .build());
            }
        }
    }

    @Scheduled(fixedRate = 25_000L)
    public void sendSseHeartbeats() {
        dashboardAndStreamService.sendHeartbeats();
    }
}
