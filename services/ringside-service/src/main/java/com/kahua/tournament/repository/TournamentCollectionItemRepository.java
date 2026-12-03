package com.kahua.tournament.repository;

import com.kahua.tournament.entity.TournamentCollectionItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TournamentCollectionItemRepository extends JpaRepository<TournamentCollectionItem, UUID> {
    List<TournamentCollectionItem> findByOrgIdAndIsActiveTrue(UUID orgId);
    List<TournamentCollectionItem> findByCollectionIdAndOrgIdAndIsActiveTrueOrderByDisplayOrderAsc(UUID collectionId, UUID orgId);
    Optional<TournamentCollectionItem> findByIdAndOrgId(UUID id, UUID orgId);
    Optional<TournamentCollectionItem> findByCollectionIdAndOrgIdAndDisplayTextIgnoreCase(UUID collectionId, UUID orgId, String displayText);
}
