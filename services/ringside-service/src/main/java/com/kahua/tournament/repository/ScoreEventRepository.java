package com.kahua.tournament.repository;

import com.kahua.tournament.entity.ScoreEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScoreEventRepository extends JpaRepository<ScoreEvent, UUID> {
    Optional<ScoreEvent> findByIdempotencyKey(UUID idempotencyKey);
    List<ScoreEvent> findByTournamentIdAndSeqNoGreaterThanOrderBySeqNoAsc(UUID tournamentId, long afterSeq);
    List<ScoreEvent> findByMatchIdOrderBySeqNoAsc(UUID matchId);
    List<ScoreEvent> findTop100ByCloudSyncedAtUtcIsNullOrderBySeqNoAsc();

    @Query("SELECT COALESCE(MAX(s.seqNo), 0) FROM ScoreEvent s WHERE s.tournamentId = :tournamentId")
    long findMaxSeqNoByTournamentId(@Param("tournamentId") UUID tournamentId);
}
