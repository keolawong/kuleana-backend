package com.kahua.tournament.controller;

import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kahua.tournament.service.ReferenceSeedService;
import com.kuleanasystems.security.TenantSecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/tournaments")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN', 'SUPER_ADMIN', 'OWNER')")
public class AdminReferenceController {

    private final ReferenceSeedService referenceSeedService;
    private final TournamentCollectionRepository collectionRepository;
    private final TournamentCollectionItemRepository collectionItemRepository;
    private final RankRepository rankRepository;
    private final RankGroupRepository rankGroupRepository;
    private final RankGroupRankRepository rankGroupRankRepository;
    private final SchoolRepository schoolRepository;
    private final TournamentRoleRepository roleRepository;

    @PostMapping("/seed-defaults")
    public ResponseEntity<Map<String, Object>> seedDefaults(
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(referenceSeedService.ensureOrgDefaults(orgId));
    }

    @GetMapping("/collections")
    public ResponseEntity<List<TournamentCollection>> listCollections(
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(collectionRepository.findByOrgIdAndIsActiveTrueOrderByNameAsc(orgId));
    }

    @GetMapping("/collections/{name}/items")
    public ResponseEntity<List<TournamentCollectionItem>> listCollectionItemsByName(
        @PathVariable String name,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        TournamentCollection col = collectionRepository.findByOrgIdAndNameAndTournamentIdIsNull(orgId, name)
            .orElseThrow(() -> new IllegalArgumentException("Collection not found: " + name));
        return ResponseEntity.ok(
            collectionItemRepository.findByCollectionIdAndOrgIdAndIsActiveTrueOrderByDisplayOrderAsc(col.getId(), orgId)
        );
    }

    @GetMapping("/ranks")
    public ResponseEntity<List<Rank>> listRanks(
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(rankRepository.findByOrgIdOrderByDisplayOrderAsc(orgId));
    }

    @PostMapping("/ranks")
    public ResponseEntity<Rank> createRank(
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        String displayText = (String) body.get("displayText");
        String valueText = (String) body.getOrDefault("valueText", displayText);
        int displayOrder = body.get("displayOrder") instanceof Number n ? n.intValue() : 0;
        return ResponseEntity.ok(rankRepository.save(Rank.builder()
            .orgId(orgId)
            .displayText(displayText)
            .valueText(valueText)
            .displayOrder(displayOrder)
            .isActive(!Boolean.FALSE.equals(body.get("isActive")))
            .build()));
    }

    @PutMapping("/ranks/{rankId}")
    public ResponseEntity<Rank> updateRank(
        @PathVariable UUID rankId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        Rank rank = rankRepository.findByIdAndOrgId(rankId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Rank not found"));
        if (body.containsKey("displayText")) rank.setDisplayText((String) body.get("displayText"));
        if (body.containsKey("valueText")) rank.setValueText((String) body.get("valueText"));
        if (body.get("displayOrder") instanceof Number n) rank.setDisplayOrder(n.intValue());
        if (body.containsKey("isActive")) rank.setActive(Boolean.TRUE.equals(body.get("isActive")));
        rank.setUpdatedAtUtc(Instant.now());
        return ResponseEntity.ok(rankRepository.save(rank));
    }

    @GetMapping("/{tournamentId}/rank-groups")
    public ResponseEntity<List<RankGroup>> listRankGroups(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(rankGroupRepository.findByTournamentIdAndOrgIdOrderByNameAsc(tournamentId, orgId));
    }

    @PostMapping("/{tournamentId}/rank-groups")
    public ResponseEntity<RankGroup> createRankGroup(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        String name = (String) body.get("name");
        return ResponseEntity.ok(rankGroupRepository.save(RankGroup.builder()
            .orgId(orgId)
            .tournamentId(tournamentId)
            .name(name)
            .displayName((String) body.getOrDefault("displayName", name))
            .description((String) body.get("description"))
            .isActive(!Boolean.FALSE.equals(body.get("isActive")))
            .build()));
    }

    @PutMapping("/rank-groups/{rankGroupId}")
    public ResponseEntity<RankGroup> updateRankGroup(
        @PathVariable UUID rankGroupId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        RankGroup rg = rankGroupRepository.findByIdAndOrgId(rankGroupId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("RankGroup not found"));
        if (body.containsKey("name")) rg.setName((String) body.get("name"));
        if (body.containsKey("displayName")) rg.setDisplayName((String) body.get("displayName"));
        if (body.containsKey("description")) rg.setDescription((String) body.get("description"));
        if (body.containsKey("isActive")) rg.setActive(Boolean.TRUE.equals(body.get("isActive")));
        rg.setUpdatedAtUtc(Instant.now());
        return ResponseEntity.ok(rankGroupRepository.save(rg));
    }

    @GetMapping("/rank-groups/{rankGroupId}/ranks")
    public ResponseEntity<List<RankGroupRank>> listRankGroupRanks(
        @PathVariable UUID rankGroupId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(rankGroupRankRepository.findByRankGroupIdAndOrgIdAndIsActiveTrue(rankGroupId, orgId));
    }

    @PostMapping("/rank-groups/{rankGroupId}/ranks")
    public ResponseEntity<RankGroupRank> addRankToGroup(
        @PathVariable UUID rankGroupId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        UUID rankId = UUID.fromString(String.valueOf(body.get("rankId")));
        return ResponseEntity.ok(rankGroupRankRepository.findByRankGroupIdAndRankIdAndOrgId(rankGroupId, rankId, orgId)
            .map(existing -> {
                existing.setActive(true);
                return rankGroupRankRepository.save(existing);
            })
            .orElseGet(() -> rankGroupRankRepository.save(RankGroupRank.builder()
                .orgId(orgId)
                .rankGroupId(rankGroupId)
                .rankId(rankId)
                .build())));
    }

    @DeleteMapping("/rank-group-ranks/{id}")
    public ResponseEntity<Void> removeRankFromGroup(
        @PathVariable UUID id,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        RankGroupRank rgr = rankGroupRankRepository.findByIdAndOrgId(id, orgId)
            .orElseThrow(() -> new IllegalArgumentException("RankGroupRank not found"));
        rgr.setActive(false);
        rankGroupRankRepository.save(rgr);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/schools")
    public ResponseEntity<List<School>> listSchools(
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(schoolRepository.findByOrgIdOrderByNameAsc(orgId));
    }

    @PostMapping("/schools")
    public ResponseEntity<School> createSchool(
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        String name = (String) body.get("name");
        UUID stateItemId = body.get("stateItemId") != null ? UUID.fromString(String.valueOf(body.get("stateItemId"))) : null;
        return ResponseEntity.ok(schoolRepository.save(School.builder()
            .orgId(orgId)
            .name(name)
            .displayName((String) body.getOrDefault("displayName", name))
            .abbreviation((String) body.get("abbreviation"))
            .contactName((String) body.get("contactName"))
            .contactEmail((String) body.get("contactEmail"))
            .city((String) body.get("city"))
            .stateItemId(stateItemId)
            .isActive(!Boolean.FALSE.equals(body.get("isActive")))
            .build()));
    }

    @PutMapping("/schools/{schoolId}")
    public ResponseEntity<School> updateSchool(
        @PathVariable UUID schoolId,
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        @RequestBody Map<String, Object> body,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        School school = schoolRepository.findByIdAndOrgId(schoolId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("School not found"));
        if (body.containsKey("name")) school.setName((String) body.get("name"));
        if (body.containsKey("displayName")) school.setDisplayName((String) body.get("displayName"));
        if (body.containsKey("abbreviation")) school.setAbbreviation((String) body.get("abbreviation"));
        if (body.containsKey("contactName")) school.setContactName((String) body.get("contactName"));
        if (body.containsKey("contactEmail")) school.setContactEmail((String) body.get("contactEmail"));
        if (body.containsKey("city")) school.setCity((String) body.get("city"));
        if (body.containsKey("stateItemId")) {
            school.setStateItemId(body.get("stateItemId") != null ? UUID.fromString(String.valueOf(body.get("stateItemId"))) : null);
        }
        if (body.containsKey("isActive")) school.setActive(Boolean.TRUE.equals(body.get("isActive")));
        school.setUpdatedAtUtc(Instant.now());
        return ResponseEntity.ok(schoolRepository.save(school));
    }

    @GetMapping("/roles")
    public ResponseEntity<List<TournamentRole>> listRoles(
        @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
        Authentication auth
    ) {
        UUID orgId = TenantSecurityUtil.resolveEffectiveOrgId(orgIdHeader, auth);
        return ResponseEntity.ok(roleRepository.findByOrgIdAndIsActiveTrueOrderByNameAsc(orgId));
    }
}
