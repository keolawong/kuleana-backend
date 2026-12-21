package com.kahua.tournament.repository;

import com.kahua.tournament.entity.BracketAuditLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface BracketAuditLogRepository extends JpaRepository<BracketAuditLog, UUID> {
    List<BracketAuditLog> findByDivisionRunIdOrderByCreatedAtUtcDesc(UUID divisionRunId);
    List<BracketAuditLog> findByDivisionRunIdAndOrgIdOrderByCreatedAtUtcDesc(UUID divisionRunId, UUID orgId);
    List<BracketAuditLog> findByTournamentIdOrderByCreatedAtUtcDesc(UUID tournamentId);
}
