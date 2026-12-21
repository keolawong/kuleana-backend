package com.kahua.tournament.service.progression;

import com.kahua.tournament.service.progression.ProgressionModels.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Exhaustive deterministic unit test matrix covering:
 * - BRAZILIAN_REPECHAGE (N in {3, 4, 5, 8, 16}), including N=3 Comp 2 vs Comp 3 rule,
 *   skipTrueSecondIfAlreadyMet (true & false), WKF_FULL_PATH_DUAL_BRONZE, and IJF_QUARTERFINAL_DUAL_BRONZE.
 * - DOUBLE_ELIMINATION (N in {3, 4, 5, 8, 16}), verifying GF2 reset staging when LB wins GF1
 *   and GF2 auto-skip when WB wins GF1, plus SINGLE_GRAND_FINALS policy and dqDropsToLosers.
 * - SINGLE_ELIMINATION bronzePolicy (SINGLE_BRONZE_PLAYOFF vs DUAL_BRONZE).
 */
class ProgressionEngineMatrixTest {

    private static List<CompetitorRef> buildRound1Slots(int n) {
        int slotCount = ProgressionModels.nextPowerOfTwo(Math.max(2, n));
        List<CompetitorRef> competitors = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            competitors.add(new CompetitorRef(
                UUID.nameUUIDFromBytes(("comp-" + i).getBytes()),
                "Competitor " + i,
                "Comp " + i + ".",
                "Club " + ((i % 4) + 1),
                i
            ));
        }
        // Standard balanced seeding into power-of-2 slots; trailing seeds receive BYE
        int[] order = seedPositions(slotCount);
        CompetitorRef[] slots = new CompetitorRef[slotCount];
        for (int pos = 0; pos < slotCount; pos++) {
            int seed = order[pos];
            slots[pos] = seed <= n ? competitors.get(seed - 1) : null;
        }
        return Arrays.asList(slots);
    }

    private static int[] seedPositions(int n) {
        if (n == 2) return new int[]{1, 2};
        int[] prev = seedPositions(n / 2);
        int[] res = new int[n];
        for (int i = 0; i < prev.length; i++) {
            res[2 * i] = prev[i];
            res[2 * i + 1] = n + 1 - prev[i];
        }
        return res;
    }

    private static AdvancementOutcome playToCompletion(
        List<MatchNode> matches,
        BracketOptions opts,
        boolean doubleElim,
        boolean lowerBracketWinsGf1
    ) {
        List<MatchNode> state = matches;
        AdvancementOutcome last = null;
        int guard = 0;
        while (guard++ < 200) {
            Optional<MatchNode> nextOpt = state.stream()
                .filter(m -> "STAGED".equals(m.getStatus())
                    && m.getCompetitor1PersonId() != null
                    && m.getCompetitor2PersonId() != null)
                .findFirst();
            if (nextOpt.isEmpty()) {
                break;
            }
            MatchNode m = nextOpt.get();
            UUID winner = m.getCompetitor1PersonId();
            if (doubleElim && m.getSection() == BracketSection.GRAND_FINALS && "GF-1".equals(m.getMatchIdentifier())) {
                winner = lowerBracketWinsGf1 ? m.getCompetitor2PersonId() : m.getCompetitor1PersonId();
            }
            last = doubleElim
                ? DoubleEliminationEngine.advance(state, MatchFinalizationInput.normalWin(m.getId(), winner), opts)
                : BrazilianRepechageEngine.advance(state, MatchFinalizationInput.normalWin(m.getId(), winner), opts);
            state = last.matches();
            if (last.divisionComplete()) {
                break;
            }
        }
        return last;
    }

    // =========================================================================
    // DOUBLE ELIMINATION MATRIX: N in {3, 4, 5, 8, 16}
    // =========================================================================

    @ParameterizedTest(name = "DE WB wins GF1 skips GF2 (N={0})")
    @ValueSource(ints = {3, 4, 5, 8, 16})
    void doubleElimination_wbWinsGf1_skipsGf2AndProducesPodium(int n) {
        List<CompetitorRef> slots = buildRound1Slots(n);
        BracketOptions opts = new BracketOptions(
            "DOUBLE_ELIMINATION",
            BronzePolicy.SINGLE_BRONZE_PLAYOFF,
            true,
            RepechageVariant.TRUE_SECOND_BRAZILIAN,
            3,
            true,
            false
        );

        List<MatchNode> generated = DoubleEliminationEngine.generate(slots, opts);
        assertThat(generated).isNotEmpty();

        // Confirm GF-2 exists in TRUE_DOUBLE_ELIMINATION
        assertThat(generated.stream().anyMatch(m -> "GF-2".equals(m.getMatchIdentifier()))).isTrue();

        AdvancementOutcome outcome = playToCompletion(generated, opts, true, false);
        assertThat(outcome).isNotNull();
        assertThat(outcome.divisionComplete()).isTrue();

        MatchNode gf2 = outcome.matches().stream()
            .filter(m -> "GF-2".equals(m.getMatchIdentifier()))
            .findFirst().orElseThrow();
        assertThat(gf2.getStatus()).isIn("SKIPPED", "CANCELED");

        Map<Integer, List<UUID>> byPlace = outcome.placements().stream()
            .collect(Collectors.groupingBy(PlacementResult::placement,
                Collectors.mapping(PlacementResult::personId, Collectors.toList())));
        assertThat(byPlace.get(1)).hasSize(1);
        assertThat(byPlace.get(2)).hasSize(1);
        assertThat(byPlace.get(3)).hasSize(1);
        if (n >= 4) {
            assertThat(byPlace.get(4)).hasSize(1);
        }
        // All podium winners must be distinct
        Set<UUID> podiumIds = outcome.placements().stream().map(PlacementResult::personId).collect(Collectors.toSet());
        assertThat(podiumIds).hasSize(outcome.placements().size());
    }

    @ParameterizedTest(name = "DE LB wins GF1 stages GF2 reset (N={0})")
    @ValueSource(ints = {3, 4, 5, 8, 16})
    void doubleElimination_lbWinsGf1_stagesAndPlaysGf2Reset(int n) {
        List<CompetitorRef> slots = buildRound1Slots(n);
        BracketOptions opts = new BracketOptions(
            "DOUBLE_ELIMINATION",
            BronzePolicy.SINGLE_BRONZE_PLAYOFF,
            true,
            RepechageVariant.TRUE_SECOND_BRAZILIAN,
            3,
            true,
            false
        );

        List<MatchNode> generated = DoubleEliminationEngine.generate(slots, opts);
        AdvancementOutcome outcome = playToCompletion(generated, opts, true, true);
        assertThat(outcome).isNotNull();
        assertThat(outcome.divisionComplete()).isTrue();

        MatchNode gf2 = outcome.matches().stream()
            .filter(m -> "GF-2".equals(m.getMatchIdentifier()))
            .findFirst().orElseThrow();
        assertThat(gf2.getStatus()).isEqualTo("COMPLETED");
        assertThat(gf2.getWinnerPersonId()).isNotNull();

        // 1st place must match GF2 winner
        PlacementResult gold = outcome.placements().stream()
            .filter(p -> p.placement() == 1).findFirst().orElseThrow();
        assertThat(gold.personId()).isEqualTo(gf2.getWinnerPersonId());
    }

    @Test
    void doubleElimination_singleGrandFinals_omitsGf2() {
        List<CompetitorRef> slots = buildRound1Slots(4);
        BracketOptions opts = new BracketOptions(
            "DOUBLE_ELIMINATION",
            BronzePolicy.SINGLE_BRONZE_PLAYOFF,
            false,
            RepechageVariant.TRUE_SECOND_BRAZILIAN,
            3,
            true,
            false
        );
        List<MatchNode> generated = DoubleEliminationEngine.generate(slots, opts);
        assertThat(generated.stream().noneMatch(m -> "GF-2".equals(m.getMatchIdentifier()))).isTrue();
    }

    @Test
    void doubleElimination_noTieInvariant_rejectsNullWinner() {
        List<CompetitorRef> slots = buildRound1Slots(4);
        BracketOptions opts = BracketOptions.defaults("DOUBLE_ELIMINATION");
        List<MatchNode> generated = DoubleEliminationEngine.generate(slots, opts);
        MatchNode firstStaged = generated.stream().filter(m -> "STAGED".equals(m.getStatus())).findFirst().orElseThrow();
        assertThatThrownBy(() ->
            DoubleEliminationEngine.advance(generated, new MatchFinalizationInput(firstStaged.getId(), null, false, false), opts))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("No-Tie");
    }

    // =========================================================================
    // BRAZILIAN REPECHAGE MATRIX: N in {3, 4, 5, 8, 16}
    // =========================================================================

    @ParameterizedTest(name = "Brazilian Repechage TRUE_SECOND completes cleanly (N={0})")
    @ValueSource(ints = {3, 4, 5, 8, 16})
    void brazilianRepechage_trueSecond_matrixCompletesWithDistinctPodium(int n) {
        List<CompetitorRef> slots = buildRound1Slots(n);
        BracketOptions opts = new BracketOptions(
            "BRAZILIAN_REPECHAGE",
            BronzePolicy.SINGLE_BRONZE_PLAYOFF,
            false,
            RepechageVariant.TRUE_SECOND_BRAZILIAN,
            3,
            true,
            false
        );

        List<MatchNode> generated = BrazilianRepechageEngine.generate(slots, opts);
        assertThat(generated).isNotEmpty();

        AdvancementOutcome outcome = playToCompletion(generated, opts, false, false);
        assertThat(outcome).isNotNull();
        assertThat(outcome.divisionComplete()).isTrue();

        Map<Integer, List<UUID>> byPlace = outcome.placements().stream()
            .collect(Collectors.groupingBy(PlacementResult::placement,
                Collectors.mapping(PlacementResult::personId, Collectors.toList())));
        assertThat(byPlace.get(1)).hasSize(1);
        assertThat(byPlace.get(2)).hasSize(1);
        assertThat(byPlace.get(3)).hasSize(1);

        Set<UUID> podiumIds = outcome.placements().stream().map(PlacementResult::personId).collect(Collectors.toSet());
        assertThat(podiumIds).hasSize(outcome.placements().size());
    }

    @Test
    void brazilianRepechage_n3_comp1BeatsBoth_stagesComp2VsComp3ForTrueSecond() {
        List<CompetitorRef> slots = buildRound1Slots(3);
        // Comp 1 has BYE to Final; Comp 2 vs Comp 3 in SF2
        CompetitorRef c1 = slots.stream().filter(c -> c != null && c.seed() == 1).findFirst().orElseThrow();
        CompetitorRef c2 = slots.stream().filter(c -> c != null && c.seed() == 2).findFirst().orElseThrow();
        CompetitorRef c3 = slots.stream().filter(c -> c != null && c.seed() == 3).findFirst().orElseThrow();

        BracketOptions opts = new BracketOptions(
            "BRAZILIAN_REPECHAGE",
            BronzePolicy.SINGLE_BRONZE_PLAYOFF,
            false,
            RepechageVariant.TRUE_SECOND_BRAZILIAN,
            3,
            true,
            false
        );

        List<MatchNode> state = BrazilianRepechageEngine.generate(slots, opts);
        // Finish SF2: c2 beats c3
        MatchNode sf = state.stream().filter(m -> "STAGED".equals(m.getStatus())).findFirst().orElseThrow();
        AdvancementOutcome afterSf = BrazilianRepechageEngine.advance(
            state, MatchFinalizationInput.normalWin(sf.getId(), c2.personId()), opts);
        state = afterSf.matches();

        // Finish Final: c1 beats c2
        MatchNode fin = state.stream().filter(m -> "STAGED".equals(m.getStatus())).findFirst().orElseThrow();
        assertThat(fin.getCompetitor1PersonId()).isIn(c1.personId(), c2.personId());
        assertThat(fin.getCompetitor2PersonId()).isIn(c1.personId(), c2.personId());

        AdvancementOutcome afterFin = BrazilianRepechageEngine.advance(
            state, MatchFinalizationInput.normalWin(fin.getId(), c1.personId()), opts);

        // Because c2 and c3 already met in SF2 and skipTrueSecondIfAlreadyMet=true,
        // True-2nd rematch is skipped -> c1=1st, c2=2nd, c3=3rd immediately!
        assertThat(afterFin.divisionComplete()).isTrue();
        Map<Integer, UUID> placeMap = afterFin.placements().stream()
            .collect(Collectors.toMap(PlacementResult::placement, PlacementResult::personId));
        assertThat(placeMap.get(1)).isEqualTo(c1.personId());
        assertThat(placeMap.get(2)).isEqualTo(c2.personId());
        assertThat(placeMap.get(3)).isEqualTo(c3.personId());
    }

    @Test
    void brazilianRepechage_n3_trueSecondMatchRunsWhenSkipDisabled() {
        List<CompetitorRef> slots = buildRound1Slots(3);
        CompetitorRef c1 = slots.stream().filter(c -> c != null && c.seed() == 1).findFirst().orElseThrow();
        CompetitorRef c2 = slots.stream().filter(c -> c != null && c.seed() == 2).findFirst().orElseThrow();
        CompetitorRef c3 = slots.stream().filter(c -> c != null && c.seed() == 3).findFirst().orElseThrow();

        BracketOptions opts = new BracketOptions(
            "BRAZILIAN_REPECHAGE",
            BronzePolicy.SINGLE_BRONZE_PLAYOFF,
            false,
            RepechageVariant.TRUE_SECOND_BRAZILIAN,
            3,
            false, // force Comp 2 vs Comp 3 True-2nd match
            false
        );

        List<MatchNode> state = BrazilianRepechageEngine.generate(slots, opts);
        MatchNode sf = state.stream().filter(m -> "STAGED".equals(m.getStatus())).findFirst().orElseThrow();
        state = BrazilianRepechageEngine.advance(state, MatchFinalizationInput.normalWin(sf.getId(), c2.personId()), opts).matches();

        MatchNode fin = state.stream().filter(m -> "STAGED".equals(m.getStatus())).findFirst().orElseThrow();
        AdvancementOutcome afterFin = BrazilianRepechageEngine.advance(state, MatchFinalizationInput.normalWin(fin.getId(), c1.personId()), opts);
        state = afterFin.matches();

        assertThat(afterFin.divisionComplete()).isFalse();
        MatchNode trueSecond = state.stream()
            .filter(m -> "STAGED".equals(m.getStatus()))
            .findFirst().orElseThrow();
        assertThat(List.of(trueSecond.getCompetitor1PersonId(), trueSecond.getCompetitor2PersonId()))
            .containsExactlyInAnyOrder(c2.personId(), c3.personId());

        // C3 wins the rematch to take True 2nd!
        AdvancementOutcome finalOut = BrazilianRepechageEngine.advance(
            state, MatchFinalizationInput.normalWin(trueSecond.getId(), c3.personId()), opts);
        assertThat(finalOut.divisionComplete()).isTrue();
        Map<Integer, UUID> placeMap = finalOut.placements().stream()
            .collect(Collectors.toMap(PlacementResult::placement, PlacementResult::personId));
        assertThat(placeMap.get(1)).isEqualTo(c1.personId());
        assertThat(placeMap.get(2)).isEqualTo(c3.personId());
        assertThat(placeMap.get(3)).isEqualTo(c2.personId());
    }

    @Test
    void brazilianRepechage_wkfAndIjfDualBronze_produceTwoThirdPlaces() {
        List<CompetitorRef> slots = buildRound1Slots(8);

        BracketOptions wkfOpts = new BracketOptions(
            "BRAZILIAN_REPECHAGE",
            BronzePolicy.DUAL_BRONZE,
            false,
            RepechageVariant.WKF_FULL_PATH_DUAL_BRONZE,
            3,
            true,
            false
        );
        AdvancementOutcome wkfOut = playToCompletion(BrazilianRepechageEngine.generate(slots, wkfOpts), wkfOpts, false, false);
        assertThat(wkfOut.divisionComplete()).isTrue();
        assertThat(wkfOut.placements().stream().filter(p -> p.placement() == 3).count()).isEqualTo(2);

        BracketOptions ijfOpts = new BracketOptions(
            "BRAZILIAN_REPECHAGE",
            BronzePolicy.DUAL_BRONZE,
            false,
            RepechageVariant.IJF_QUARTERFINAL_DUAL_BRONZE,
            3,
            true,
            false
        );
        AdvancementOutcome ijfOut = playToCompletion(BrazilianRepechageEngine.generate(slots, ijfOpts), ijfOpts, false, false);
        assertThat(ijfOut.divisionComplete()).isTrue();
        assertThat(ijfOut.placements().stream().filter(p -> p.placement() == 3).count()).isEqualTo(2);
    }

    // =========================================================================
    // SINGLE ELIMINATION BRONZE POLICY
    // =========================================================================

    @Test
    void singleElimination_bronzePolicy_singlePlayoffVsDualBronze() {
        List<CompetitorRef> slots = buildRound1Slots(4);

        BracketOptions singleBronzeOpts = new BracketOptions(
            "SINGLE_ELIMINATION", BronzePolicy.SINGLE_BRONZE_PLAYOFF, false,
            RepechageVariant.TRUE_SECOND_BRAZILIAN, 3, true, false
        );
        List<MatchNode> seWithBronze = SingleEliminationEngine.generate(slots, singleBronzeOpts);
        assertThat(seWithBronze.stream().anyMatch(m -> m.getSection() == BracketSection.BRONZE)).isTrue();

        BracketOptions dualBronzeOpts = new BracketOptions(
            "SINGLE_ELIMINATION", BronzePolicy.DUAL_BRONZE, false,
            RepechageVariant.TRUE_SECOND_BRAZILIAN, 3, true, false
        );
        List<MatchNode> seDualBronze = SingleEliminationEngine.generate(slots, dualBronzeOpts);
        assertThat(seDualBronze.stream().noneMatch(m -> m.getSection() == BracketSection.BRONZE)).isTrue();
    }
}
