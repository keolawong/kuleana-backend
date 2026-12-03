package com.kahua.tournament.repository;

import com.kahua.tournament.entity.RankGroupRank;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RankGroupRankRepository extends JpaRepository<RankGroupRank, UUID> {
    List<RankGroupRank> findByRankGroupIdAndOrgIdAndIsActiveTrue(UUID rankGroupId, UUID orgId);
    Optional<RankGroupRank> findByRankGroupIdAndRankIdAndOrgId(UUID rankGroupId, UUID rankId, UUID orgId);
    Optional<RankGroupRank> findByIdAndOrgId(UUID id, UUID orgId);
}
