package com.kahua.tournament.service;

import com.kahua.tournament.entity.TournamentCollection;
import com.kahua.tournament.entity.TournamentCollectionItem;
import com.kahua.tournament.entity.TournamentRole;
import com.kahua.tournament.repository.TournamentCollectionItemRepository;
import com.kahua.tournament.repository.TournamentCollectionRepository;
import com.kahua.tournament.repository.TournamentRoleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Idempotently seeds org-scoped reference collections (gender, us_states) and tournament roles.
 */
@Service
@RequiredArgsConstructor
public class ReferenceSeedService {

    private static final List<String[]> GENDERS = List.of(
        new String[]{"Female", "F"},
        new String[]{"Male", "M"}
    );

    private static final List<String[]> US_STATES = List.of(
        new String[]{"Alabama", "AL"}, new String[]{"Alaska", "AK"}, new String[]{"Arizona", "AZ"},
        new String[]{"Arkansas", "AR"}, new String[]{"California", "CA"}, new String[]{"Colorado", "CO"},
        new String[]{"Connecticut", "CT"}, new String[]{"Delaware", "DE"}, new String[]{"Florida", "FL"},
        new String[]{"Georgia", "GA"}, new String[]{"Hawaii", "HI"}, new String[]{"Idaho", "ID"},
        new String[]{"Illinois", "IL"}, new String[]{"Indiana", "IN"}, new String[]{"Iowa", "IA"},
        new String[]{"Kansas", "KS"}, new String[]{"Kentucky", "KY"}, new String[]{"Louisiana", "LA"},
        new String[]{"Maine", "ME"}, new String[]{"Maryland", "MD"}, new String[]{"Massachusetts", "MA"},
        new String[]{"Michigan", "MI"}, new String[]{"Minnesota", "MN"}, new String[]{"Mississippi", "MS"},
        new String[]{"Missouri", "MO"}, new String[]{"Montana", "MT"}, new String[]{"Nebraska", "NE"},
        new String[]{"Nevada", "NV"}, new String[]{"New Hampshire", "NH"}, new String[]{"New Jersey", "NJ"},
        new String[]{"New Mexico", "NM"}, new String[]{"New York", "NY"}, new String[]{"North Carolina", "NC"},
        new String[]{"North Dakota", "ND"}, new String[]{"Ohio", "OH"}, new String[]{"Oklahoma", "OK"},
        new String[]{"Oregon", "OR"}, new String[]{"Pennsylvania", "PA"}, new String[]{"Rhode Island", "RI"},
        new String[]{"South Carolina", "SC"}, new String[]{"South Dakota", "SD"}, new String[]{"Tennessee", "TN"},
        new String[]{"Texas", "TX"}, new String[]{"Utah", "UT"}, new String[]{"Vermont", "VT"},
        new String[]{"Virginia", "VA"}, new String[]{"Washington", "WA"}, new String[]{"West Virginia", "WV"},
        new String[]{"Wisconsin", "WI"}, new String[]{"Wyoming", "WY"}, new String[]{"District of Columbia", "DC"}
    );

    private static final List<String[]> DEFAULT_ROLES = List.of(
        new String[]{"ATHLETE", "Athlete", "Tournament competitor"},
        new String[]{"COACH", "Coach", "School or club coach"},
        new String[]{"CHECKED_IN", "Checked In", "Completed day-of-event check-in"},
        new String[]{"BADGE_PRINTED", "Badge Printed", "Physical credential printed"}
    );

    private final TournamentCollectionRepository collectionRepository;
    private final TournamentCollectionItemRepository collectionItemRepository;
    private final TournamentRoleRepository roleRepository;

    @Transactional
    public Map<String, Object> ensureOrgDefaults(UUID orgId) {
        TournamentCollection genderCol = ensureCollection(orgId, "gender", "Gender", "Standard competitor genders", GENDERS);
        TournamentCollection statesCol = ensureCollection(orgId, "us_states", "US States", "United States jurisdictions", US_STATES);

        for (String[] roleDef : DEFAULT_ROLES) {
            roleRepository.findByOrgIdAndNameIgnoreCase(orgId, roleDef[0])
                .orElseGet(() -> roleRepository.save(TournamentRole.builder()
                    .orgId(orgId)
                    .name(roleDef[0])
                    .displayName(roleDef[1])
                    .description(roleDef[2])
                    .build()));
        }

        return Map.of(
            "genderCollectionId", genderCol.getId(),
            "genders", collectionItemRepository.findByCollectionIdAndOrgIdAndIsActiveTrueOrderByDisplayOrderAsc(genderCol.getId(), orgId),
            "statesCollectionId", statesCol.getId(),
            "roles", roleRepository.findByOrgIdAndIsActiveTrueOrderByNameAsc(orgId)
        );
    }

    private TournamentCollection ensureCollection(
        UUID orgId,
        String name,
        String displayName,
        String description,
        List<String[]> items
    ) {
        TournamentCollection col = collectionRepository.findByOrgIdAndNameAndTournamentIdIsNull(orgId, name)
            .orElseGet(() -> collectionRepository.save(TournamentCollection.builder()
                .orgId(orgId)
                .name(name)
                .displayName(displayName)
                .description(description)
                .build()));

        List<TournamentCollectionItem> existing = collectionItemRepository
            .findByCollectionIdAndOrgIdAndIsActiveTrueOrderByDisplayOrderAsc(col.getId(), orgId);
        if (existing.isEmpty()) {
            int order = 1;
            for (String[] item : items) {
                collectionItemRepository.save(TournamentCollectionItem.builder()
                    .orgId(orgId)
                    .collectionId(col.getId())
                    .displayText(item[0])
                    .valueText(item[1])
                    .displayOrder(order++)
                    .build());
            }
        }
        return col;
    }
}
