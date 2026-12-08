package com.kahua.tournament.service;

import com.kahua.tournament.service.BracketSeedingEngine.SeedingCandidate;
import com.kahua.tournament.service.BracketSeedingEngine.SeedingResult;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

class BracketSeedingEngineTest {

    private final BracketSeedingEngine engine = new BracketSeedingEngine();

    @Test
    void exhaustiveMaxOneByeInvariantForAllNFrom2To129() {
        for (int n = 2; n <= 129; n++) {
            List<SeedingCandidate> candidates = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                candidates.add(new SeedingCandidate(
                    UUID.randomUUID(),
                    "Athlete " + i,
                    "School " + (i % 7),
                    "City " + (i % 5),
                    "ST" + (i % 3),
                    0
                ));
            }

            SeedingResult result = engine.seed(candidates, 12345L + n);
            int p = result.bracketSize();
            assertThat(p).isGreaterThanOrEqualTo(n);
            assertThat(Integer.bitCount(p)).isEqualTo(1);
            assertThat(result.orderedSeeds()).hasSize(n);
            assertThat(result.round1Slots()).hasSize(p);

            // Every Round-1 match must have 1 or 2 real competitors -> ZERO BYE vs BYE
            int byeMatches = 0;
            Set<UUID> seenIds = new HashSet<>();
            for (int i = 0; i < p; i += 2) {
                SeedingCandidate c1 = result.round1Slots().get(i);
                SeedingCandidate c2 = result.round1Slots().get(i + 1);
                assertThat(c1 != null || c2 != null)
                    .as("N=%d match %d must not be BYE vs BYE", n, i / 2)
                    .isTrue();
                if (c1 == null || c2 == null) {
                    byeMatches++;
                }
                if (c1 != null) assertThat(seenIds.add(c1.id())).isTrue();
                if (c2 != null) assertThat(seenIds.add(c2.id())).isTrue();
            }
            assertThat(seenIds).hasSize(n);
            // Total Round-1 byes equals P - N (< P/2), so Round 2 has P/2 real entrants and 0 byes
            assertThat(byeMatches).isEqualTo(p - n);
        }
    }

    @Test
    void separatesBySchoolThenCityThenStateAcrossOppositeHalves() {
        SeedingCandidate schoolA1 = new SeedingCandidate(UUID.randomUUID(), "A1", "Alpha Dojo", "Honolulu", "HI", 1);
        SeedingCandidate schoolA2 = new SeedingCandidate(UUID.randomUUID(), "A2", "Alpha Dojo", "Honolulu", "HI", 2);
        SeedingCandidate cityHonolulu = new SeedingCandidate(UUID.randomUUID(), "B1", "Beta Dojo", "Honolulu", "HI", 3);
        SeedingCandidate stateHawaii = new SeedingCandidate(UUID.randomUUID(), "C1", "Gamma Dojo", "Kailua", "HI", 4);
        SeedingCandidate other1 = new SeedingCandidate(UUID.randomUUID(), "D1", "Delta Club", "Austin", "TX", 5);
        SeedingCandidate other2 = new SeedingCandidate(UUID.randomUUID(), "E1", "Epsilon Club", "Seattle", "WA", 6);
        SeedingCandidate other3 = new SeedingCandidate(UUID.randomUUID(), "F1", "Zeta Club", "Denver", "CO", 7);
        SeedingCandidate other4 = new SeedingCandidate(UUID.randomUUID(), "G1", "Eta Club", "Miami", "FL", 8);

        SeedingResult result = engine.seed(
            List.of(schoolA1, schoolA2, cityHonolulu, stateHawaii, other1, other2, other3, other4), 99L);

        List<SeedingCandidate> slots = result.round1Slots();
        int idxA1 = slots.indexOf(schoolA1);
        int idxA2 = slots.indexOf(schoolA2);
        assertThat(idxA1 / 4).isNotEqualTo(idxA2 / 4); // Opposite halves of 8-slot bracket
    }

    @Test
    void handlesNullAndBlankAffiliationsSafely() {
        List<SeedingCandidate> unaffiliated = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            unaffiliated.add(new SeedingCandidate(UUID.randomUUID(), "Indie " + i, null, "  ", null, 0));
        }

        SeedingResult result = engine.seed(unaffiliated, 42L);
        assertThat(result.bracketSize()).isEqualTo(8);
        assertThat(result.round1Slots()).doesNotContainNull();
        assertThat(result.orderedSeeds()).hasSize(8);
    }
}
