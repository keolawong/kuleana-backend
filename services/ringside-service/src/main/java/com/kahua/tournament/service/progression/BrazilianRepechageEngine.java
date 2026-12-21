package com.kahua.tournament.service.progression;

import com.kahua.tournament.service.progression.ProgressionModels.*;
import static com.kahua.tournament.service.progression.ProgressionModels.*;

import java.util.*;

/**
 * Pure deterministic Brazilian Repechage engine supporting:
 * - TRUE_SECOND_BRAZILIAN (default): Dynamic repechage slotting once Finalists are known,
 *   repechage winner faces Silver Finalist for True 2nd, with skipTrueSecondIfAlreadyMet check,
 *   and explicit 3-competitor rule (auto-stages Comp 2 vs Comp 3 when Comp 1 beats both).
 * - WKF_FULL_PATH_DUAL_BRONZE: Two independent half-ladders for losers to Finalist A & B,
 *   supporting DUAL_BRONZE or SINGLE_BRONZE_PLAYOFF.
 * - IJF_QUARTERFINAL_DUAL_BRONZE: Quarterfinal losers cross over to face Semifinal losers,
 *   supporting DUAL_BRONZE or SINGLE_BRONZE_PLAYOFF.
 *
 * Enforces repechageMinCompetitors >= 3 (falls back to SingleEliminationEngine below threshold).
 */
public final class BrazilianRepechageEngine {

    private BrazilianRepechageEngine() {}

    public static List<MatchNode> generate(List<CompetitorRef> round1Slots, BracketOptions options) {
        if (round1Slots == null || round1Slots.size() < 2) {
            return List.of();
        }
        long realCount = round1Slots.stream().filter(Objects::nonNull).count();
        BracketOptions opts = options != null ? options : BracketOptions.defaults("BRAZILIAN_REPECHAGE");
        int minComp = Math.max(3, opts.repechageMinCompetitors());
        if (realCount < minComp) {
            return SingleEliminationEngine.generate(round1Slots, opts);
        }

        int slotCount = round1Slots.size();
        int totalRounds = log2(slotCount);

        // 1. Generate Main Single-Elimination tree (without Single-Elim's bronze match)
        BracketOptions mainOnlyOpts = new BracketOptions(
            "SINGLE_ELIMINATION",
            BronzePolicy.DUAL_BRONZE,
            false,
            opts.repechageVariant(),
            minComp,
            opts.skipTrueSecondIfAlreadyMet(),
            opts.dqDropsToLosers()
        );
        List<MatchNode> allMatches = new ArrayList<>(SingleEliminationEngine.generate(round1Slots, mainOnlyOpts));
        int matchOrder = allMatches.size() + 1;

        RepechageVariant variant = opts.repechageVariant() != null
            ? opts.repechageVariant()
            : RepechageVariant.TRUE_SECOND_BRAZILIAN;

        if (variant == RepechageVariant.TRUE_SECOND_BRAZILIAN) {
            if (realCount == 3) {
                // Explicit 3-competitor case: only TRUE-2ND is needed (auto-staged if Comp 1 beats both)
                MatchNode trueSecond = new MatchNode(
                    UUID.randomUUID(),
                    BracketSection.REPECHAGE,
                    "True 2nd Place",
                    totalRounds + 1,
                    1,
                    matchOrder,
                    "TRUE-2ND"
                );
                trueSecond.setPlaceholder1Label("Silver Finalist");
                trueSecond.setPlaceholder2Label("Repechage Challenger");
                trueSecond.setStatus("PENDING");
                allMatches.add(trueSecond);
            } else {
                matchOrder = appendTwoHalfRepechageLadders(allMatches, totalRounds, matchOrder, true, opts);
            }
        } else if (variant == RepechageVariant.WKF_FULL_PATH_DUAL_BRONZE) {
            matchOrder = appendTwoHalfRepechageLadders(allMatches, totalRounds, matchOrder, false, opts);
        } else if (variant == RepechageVariant.IJF_QUARTERFINAL_DUAL_BRONZE) {
            appendIjfRepechageMatches(allMatches, totalRounds, matchOrder, opts);
        }

        return allMatches;
    }

    private static int appendTwoHalfRepechageLadders(
        List<MatchNode> allMatches,
        int totalMainRounds,
        int matchOrder,
        boolean isTrueSecond,
        BracketOptions opts
    ) {
        int ladderSteps = Math.max(0, totalMainRounds - 2);
        MatchNode lastA = null;
        MatchNode lastB = null;

        if (ladderSteps > 0) {
            // Half A ladder (losers to Finalist A)
            for (int step = 1; step <= ladderSteps; step++) {
                String label = (step == ladderSteps && !isTrueSecond)
                    ? "Repechage A Bronze"
                    : "Repechage A - R" + step;
                MatchNode m = new MatchNode(
                    UUID.randomUUID(),
                    BracketSection.REPECHAGE,
                    label,
                    step,
                    1,
                    matchOrder++,
                    "REP-A-R" + step
                );
                if (step == 1) {
                    m.setPlaceholder1Label("Loser of Finalist A - R1");
                    m.setPlaceholder2Label("Loser of Finalist A - R2");
                } else {
                    m.setParentMatch1Id(lastA.getId());
                    m.setPlaceholder1Label("Winner of " + lastA.getMatchIdentifier());
                    m.setPlaceholder2Label("Loser of Finalist A - R" + (step + 1));
                    lastA.setNextMatchId(m.getId());
                    lastA.setNextMatchSlot(1);
                }
                m.setStatus("PENDING");
                allMatches.add(m);
                lastA = m;
            }

            // Half B ladder (losers to Finalist B)
            for (int step = 1; step <= ladderSteps; step++) {
                String label = (step == ladderSteps && !isTrueSecond)
                    ? "Repechage B Bronze"
                    : "Repechage B - R" + step;
                MatchNode m = new MatchNode(
                    UUID.randomUUID(),
                    BracketSection.REPECHAGE,
                    label,
                    step,
                    2,
                    matchOrder++,
                    "REP-B-R" + step
                );
                if (step == 1) {
                    m.setPlaceholder1Label("Loser of Finalist B - R1");
                    m.setPlaceholder2Label("Loser of Finalist B - R2");
                } else {
                    m.setParentMatch1Id(lastB.getId());
                    m.setPlaceholder1Label("Winner of " + lastB.getMatchIdentifier());
                    m.setPlaceholder2Label("Loser of Finalist B - R" + (step + 1));
                    lastB.setNextMatchId(m.getId());
                    lastB.setNextMatchSlot(1);
                }
                m.setStatus("PENDING");
                allMatches.add(m);
                lastB = m;
            }
        }

        if (isTrueSecond) {
            MatchNode repFinal = new MatchNode(
                UUID.randomUUID(),
                BracketSection.REPECHAGE,
                "Repechage Final",
                ladderSteps + 1,
                1,
                matchOrder++,
                "REP-FINAL"
            );
            if (lastA != null && lastB != null) {
                repFinal.setParentMatch1Id(lastA.getId());
                repFinal.setParentMatch2Id(lastB.getId());
                repFinal.setPlaceholder1Label("Winner of " + lastA.getMatchIdentifier());
                repFinal.setPlaceholder2Label("Winner of " + lastB.getMatchIdentifier());
                lastA.setNextMatchId(repFinal.getId());
                lastA.setNextMatchSlot(1);
                lastB.setNextMatchId(repFinal.getId());
                lastB.setNextMatchSlot(2);
            } else {
                repFinal.setPlaceholder1Label("Loser of Finalist A - SF");
                repFinal.setPlaceholder2Label("Loser of Finalist B - SF");
            }
            repFinal.setStatus("PENDING");
            allMatches.add(repFinal);

            MatchNode trueSecond = new MatchNode(
                UUID.randomUUID(),
                BracketSection.REPECHAGE,
                "True 2nd Place",
                ladderSteps + 2,
                1,
                matchOrder++,
                "TRUE-2ND"
            );
            trueSecond.setParentMatch2Id(repFinal.getId());
            trueSecond.setPlaceholder1Label("Silver Finalist");
            trueSecond.setPlaceholder2Label("Winner of Repechage Final");
            trueSecond.setStatus("PENDING");
            allMatches.add(trueSecond);
        } else if (opts.bronzePolicy() == BronzePolicy.SINGLE_BRONZE_PLAYOFF) {
            MatchNode bronze = new MatchNode(
                UUID.randomUUID(),
                BracketSection.BRONZE,
                "3rd / 4th Place",
                ladderSteps + 1,
                1,
                matchOrder++,
                "BRONZE-1"
            );
            if (lastA != null && lastB != null) {
                bronze.setParentMatch1Id(lastA.getId());
                bronze.setParentMatch2Id(lastB.getId());
                bronze.setPlaceholder1Label("Winner of " + lastA.getMatchIdentifier());
                bronze.setPlaceholder2Label("Winner of " + lastB.getMatchIdentifier());
                lastA.setNextMatchId(bronze.getId());
                lastA.setNextMatchSlot(1);
                lastB.setNextMatchId(bronze.getId());
                lastB.setNextMatchSlot(2);
            } else {
                bronze.setPlaceholder1Label("Loser of Semifinal 1");
                bronze.setPlaceholder2Label("Loser of Semifinal 2");
            }
            bronze.setStatus("PENDING");
            allMatches.add(bronze);
        }

        return matchOrder;
    }

    private static void appendIjfRepechageMatches(
        List<MatchNode> allMatches,
        int totalMainRounds,
        int matchOrder,
        BracketOptions opts
    ) {
        if (totalMainRounds < 3) {
            // Fewer than 5 competitors (no Quarterfinals): fall back to WKF/SF bronze behavior
            appendTwoHalfRepechageLadders(allMatches, totalMainRounds, matchOrder, false, opts);
            return;
        }
        MatchNode repQf1 = new MatchNode(UUID.randomUUID(), BracketSection.REPECHAGE, "Repechage QF A", 1, 1, matchOrder++, "REP-QF-1");
        repQf1.setPlaceholder1Label("Loser of Quarterfinal 1");
        repQf1.setPlaceholder2Label("Loser of Quarterfinal 2");

        MatchNode repQf2 = new MatchNode(UUID.randomUUID(), BracketSection.REPECHAGE, "Repechage QF B", 1, 2, matchOrder++, "REP-QF-2");
        repQf2.setPlaceholder1Label("Loser of Quarterfinal 3");
        repQf2.setPlaceholder2Label("Loser of Quarterfinal 4");

        MatchNode repBronze1 = new MatchNode(UUID.randomUUID(), BracketSection.REPECHAGE, "Bronze Match A", 2, 1, matchOrder++, "REP-BRONZE-1");
        repBronze1.setParentMatch1Id(repQf1.getId());
        repBronze1.setPlaceholder1Label("Winner of REP-QF-1");
        repBronze1.setPlaceholder2Label("Loser of Semifinal 2");
        repQf1.setNextMatchId(repBronze1.getId());
        repQf1.setNextMatchSlot(1);

        MatchNode repBronze2 = new MatchNode(UUID.randomUUID(), BracketSection.REPECHAGE, "Bronze Match B", 2, 2, matchOrder++, "REP-BRONZE-2");
        repBronze2.setParentMatch1Id(repQf2.getId());
        repBronze2.setPlaceholder1Label("Winner of REP-QF-2");
        repBronze2.setPlaceholder2Label("Loser of Semifinal 1");
        repQf2.setNextMatchId(repBronze2.getId());
        repQf2.setNextMatchSlot(1);

        allMatches.add(repQf1);
        allMatches.add(repQf2);
        allMatches.add(repBronze1);
        allMatches.add(repBronze2);

        if (opts.bronzePolicy() == BronzePolicy.SINGLE_BRONZE_PLAYOFF) {
            MatchNode bronze = new MatchNode(UUID.randomUUID(), BracketSection.BRONZE, "3rd / 4th Place", 3, 1, matchOrder, "BRONZE-1");
            bronze.setParentMatch1Id(repBronze1.getId());
            bronze.setParentMatch2Id(repBronze2.getId());
            bronze.setPlaceholder1Label("Winner of Bronze Match A");
            bronze.setPlaceholder2Label("Winner of Bronze Match B");
            repBronze1.setNextMatchId(bronze.getId());
            repBronze1.setNextMatchSlot(1);
            repBronze2.setNextMatchId(bronze.getId());
            repBronze2.setNextMatchSlot(2);
            allMatches.add(bronze);
        }
    }

    public static AdvancementOutcome advance(
        List<MatchNode> matches,
        MatchFinalizationInput input,
        BracketOptions options
    ) {
        BracketOptions opts = options != null ? options : BracketOptions.defaults("BRAZILIAN_REPECHAGE");
        boolean hasRepechage = matches.stream().anyMatch(m -> m.getSection() == BracketSection.REPECHAGE);
        if (!hasRepechage) {
            return SingleEliminationEngine.advance(matches, input, opts);
        }

        Map<UUID, MatchNode> byId = new LinkedHashMap<>();
        for (MatchNode m : matches) {
            byId.put(m.getId(), m);
        }
        MatchNode match = byId.get(input.matchId());
        if (match == null) {
            throw new IllegalArgumentException("Match not found: " + input.matchId());
        }

        UUID loserId = resolveValidatedLoser(match, input.winnerPersonId());
        match.setWinnerPersonId(input.winnerPersonId());
        match.setLoserPersonId(loserId);
        match.setWinnerByDq(input.isDq());
        match.setLoserDq(input.isDq());
        match.setStatus("COMPLETED");

        // Standard winner propagation
        if (match.getNextMatchId() != null) {
            MatchNode next = byId.get(match.getNextMatchId());
            if (next != null) {
                next.assignSlot(match.getNextMatchSlot(), input.winnerPersonId());
                resolveByeCascade(next, byId);
            }
        }

        RepechageVariant variant = opts.repechageVariant() != null
            ? opts.repechageVariant()
            : RepechageVariant.TRUE_SECOND_BRAZILIAN;

        int maxMainRound = matches.stream()
            .filter(m -> m.getSection() == BracketSection.MAIN)
            .mapToInt(MatchNode::getRoundNumber)
            .max()
            .orElse(1);
        MatchNode mainFinal = matches.stream()
            .filter(m -> m.getSection() == BracketSection.MAIN && m.getRoundNumber() == maxMainRound)
            .findFirst()
            .orElse(null);

        // Dynamic repechage slotting
        if (variant == RepechageVariant.IJF_QUARTERFINAL_DUAL_BRONZE && maxMainRound >= 3) {
            tryPopulateIjfRepechage(matches, byId, maxMainRound, opts);
        } else {
            tryPopulateTwoHalfRepechage(matches, byId, maxMainRound, mainFinal, opts);
        }

        // True-2nd evaluation once Final + Repechage Final (or 3-person Final) are ready
        if (variant == RepechageVariant.TRUE_SECOND_BRAZILIAN) {
            tryStageOrSkipTrueSecond(matches, mainFinal, opts);
        }

        return computeOutcome(matches, opts);
    }

    private static void tryPopulateTwoHalfRepechage(
        List<MatchNode> matches,
        Map<UUID, MatchNode> byId,
        int maxMainRound,
        MatchNode mainFinal,
        BracketOptions opts
    ) {
        if (mainFinal == null || mainFinal.getCompetitor1PersonId() == null || mainFinal.getCompetitor2PersonId() == null) {
            return; // Wait until both Semifinals conclude and both Finalists are known
        }

        UUID finalistA = mainFinal.getCompetitor1PersonId();
        UUID finalistB = mainFinal.getCompetitor2PersonId();

        // Check if already populated
        boolean anyRepechagePopulated = matches.stream()
            .filter(m -> m.getSection() == BracketSection.REPECHAGE && !"TRUE-2ND".equals(m.getMatchIdentifier()))
            .anyMatch(m -> m.getCompetitor1PersonId() != null || m.getCompetitor2PersonId() != null || m.isSlot1Bye() || m.isSlot2Bye());
        boolean bronzeAlreadyPopulated = matches.stream()
            .filter(m -> m.getSection() == BracketSection.BRONZE)
            .anyMatch(m -> m.getCompetitor1PersonId() != null || m.getCompetitor2PersonId() != null || m.isSlot1Bye() || m.isSlot2Bye());
        if (anyRepechagePopulated || bronzeAlreadyPopulated) {
            return;
        }

        int ladderSteps = Math.max(0, maxMainRound - 2);
        List<UUID> losersToA = collectLosersToFinalist(matches, finalistA, maxMainRound, opts);
        List<UUID> losersToB = collectLosersToFinalist(matches, finalistB, maxMainRound, opts);

        if (ladderSteps == 0) {
            // N = 4 case: REP-FINAL or BRONZE-1 directly receives the 2 semifinal losers
            UUID sfLoserA = losersToA.isEmpty() ? null : losersToA.get(0);
            UUID sfLoserB = losersToB.isEmpty() ? null : losersToB.get(0);
            MatchNode directTarget = matches.stream()
                .filter(m -> "REP-FINAL".equals(m.getMatchIdentifier()) || "BRONZE-1".equals(m.getMatchIdentifier()))
                .findFirst()
                .orElse(null);
            if (directTarget != null) {
                assignOrBye(directTarget, 1, sfLoserA);
                assignOrBye(directTarget, 2, sfLoserB);
                resolveByeCascade(directTarget, byId);
            }
            return;
        }

        // Populate Half A ladder (losersToA has size maxMainRound - 1: index 0 = R1 loser, ..., index ladderSteps = SF loser)
        populateHalfLadder(matches, byId, "REP-A-R", ladderSteps, losersToA);
        populateHalfLadder(matches, byId, "REP-B-R", ladderSteps, losersToB);
    }

    private static void populateHalfLadder(
        List<MatchNode> matches,
        Map<UUID, MatchNode> byId,
        String prefix,
        int ladderSteps,
        List<UUID> losersByRound
    ) {
        for (int step = 1; step <= ladderSteps; step++) {
            String id = prefix + step;
            MatchNode m = matches.stream().filter(n -> id.equals(n.getMatchIdentifier())).findFirst().orElse(null);
            if (m == null) continue;
            if (step == 1) {
                UUID r1Loser = !losersByRound.isEmpty() ? losersByRound.get(0) : null;
                UUID r2Loser = losersByRound.size() > 1 ? losersByRound.get(1) : null;
                assignOrBye(m, 1, r1Loser);
                assignOrBye(m, 2, r2Loser);
            } else {
                UUID roundLoser = losersByRound.size() > step ? losersByRound.get(step) : null;
                assignOrBye(m, 2, roundLoser);
            }
        }
        // Cascade from step 1 upwards
        MatchNode first = matches.stream().filter(n -> (prefix + "1").equals(n.getMatchIdentifier())).findFirst().orElse(null);
        if (first != null) {
            resolveByeCascade(first, byId);
        }
    }

    private static void tryPopulateIjfRepechage(
        List<MatchNode> matches,
        Map<UUID, MatchNode> byId,
        int maxMainRound,
        BracketOptions opts
    ) {
        List<MatchNode> qfs = matches.stream()
            .filter(m -> m.getSection() == BracketSection.MAIN && m.getRoundNumber() == maxMainRound - 2)
            .sorted(Comparator.comparingInt(MatchNode::getPositionInRound))
            .toList();
        List<MatchNode> sfs = matches.stream()
            .filter(m -> m.getSection() == BracketSection.MAIN && m.getRoundNumber() == maxMainRound - 1)
            .sorted(Comparator.comparingInt(MatchNode::getPositionInRound))
            .toList();

        MatchNode repQf1 = findByIdentifier(matches, "REP-QF-1");
        MatchNode repQf2 = findByIdentifier(matches, "REP-QF-2");
        MatchNode repBronze1 = findByIdentifier(matches, "REP-BRONZE-1");
        MatchNode repBronze2 = findByIdentifier(matches, "REP-BRONZE-2");

        if (repQf1 != null && qfs.size() == 4 && repQf1.getCompetitor1PersonId() == null && !repQf1.isSlot1Bye() && qfs.get(0).isTerminal()) {
            assignOrBye(repQf1, 1, eligibleLoser(qfs.get(0), opts));
            resolveByeCascade(repQf1, byId);
        }
        if (repQf1 != null && qfs.size() == 4 && repQf1.getCompetitor2PersonId() == null && !repQf1.isSlot2Bye() && qfs.get(1).isTerminal()) {
            assignOrBye(repQf1, 2, eligibleLoser(qfs.get(1), opts));
            resolveByeCascade(repQf1, byId);
        }
        if (repQf2 != null && qfs.size() == 4 && repQf2.getCompetitor1PersonId() == null && !repQf2.isSlot1Bye() && qfs.get(2).isTerminal()) {
            assignOrBye(repQf2, 1, eligibleLoser(qfs.get(2), opts));
            resolveByeCascade(repQf2, byId);
        }
        if (repQf2 != null && qfs.size() == 4 && repQf2.getCompetitor2PersonId() == null && !repQf2.isSlot2Bye() && qfs.get(3).isTerminal()) {
            assignOrBye(repQf2, 2, eligibleLoser(qfs.get(3), opts));
            resolveByeCascade(repQf2, byId);
        }

        // Crossover: SF-2 loser -> REP-BRONZE-1 slot 2; SF-1 loser -> REP-BRONZE-2 slot 2
        if (repBronze1 != null && sfs.size() == 2 && repBronze1.getCompetitor2PersonId() == null && !repBronze1.isSlot2Bye() && sfs.get(1).isTerminal()) {
            assignOrBye(repBronze1, 2, eligibleLoser(sfs.get(1), opts));
            resolveByeCascade(repBronze1, byId);
        }
        if (repBronze2 != null && sfs.size() == 2 && repBronze2.getCompetitor2PersonId() == null && !repBronze2.isSlot2Bye() && sfs.get(0).isTerminal()) {
            assignOrBye(repBronze2, 2, eligibleLoser(sfs.get(0), opts));
            resolveByeCascade(repBronze2, byId);
        }
    }

    private static void tryStageOrSkipTrueSecond(
        List<MatchNode> matches,
        MatchNode mainFinal,
        BracketOptions opts
    ) {
        MatchNode trueSecond = findByIdentifier(matches, "TRUE-2ND");
        if (trueSecond == null || trueSecond.isTerminal() || "STAGED".equals(trueSecond.getStatus())) {
            return;
        }
        if (mainFinal == null || !"COMPLETED".equals(mainFinal.getStatus())) {
            return;
        }
        UUID silverId = mainFinal.getLoserPersonId();
        if (silverId == null) {
            trueSecond.setStatus("SKIPPED");
            return;
        }

        UUID repWinnerId;
        MatchNode repFinal = findByIdentifier(matches, "REP-FINAL");
        if (repFinal != null) {
            if (!repFinal.isTerminal()) {
                return; // Wait until Repechage Final completes
            }
            repWinnerId = repFinal.getWinnerPersonId();
        } else {
            // Explicit 3-competitor case: challenger is the single Round-1 non-BYE loser
            repWinnerId = matches.stream()
                .filter(m -> m.getSection() == BracketSection.MAIN && m.getRoundNumber() == 1 && "COMPLETED".equals(m.getStatus()))
                .map(m -> eligibleLoser(m, opts))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
        }

        if (repWinnerId == null || Objects.equals(repWinnerId, silverId)) {
            trueSecond.setStatus("SKIPPED");
            return;
        }

        boolean alreadyMet = haveAlreadyMetInMain(matches, silverId, repWinnerId);
        if (opts.skipTrueSecondIfAlreadyMet() && alreadyMet) {
            trueSecond.setStatus("SKIPPED");
            return;
        }

        trueSecond.setCompetitor1PersonId(silverId);
        trueSecond.setCompetitor2PersonId(repWinnerId);
        trueSecond.setStatus("STAGED");
    }

    public static boolean haveAlreadyMetInMain(List<MatchNode> matches, UUID personA, UUID personB) {
        if (personA == null || personB == null) return false;
        for (MatchNode m : matches) {
            if (m.getSection() != BracketSection.MAIN) continue;
            if (!"COMPLETED".equals(m.getStatus())) continue;
            boolean pairMatch =
                (Objects.equals(m.getCompetitor1PersonId(), personA) && Objects.equals(m.getCompetitor2PersonId(), personB))
                || (Objects.equals(m.getCompetitor1PersonId(), personB) && Objects.equals(m.getCompetitor2PersonId(), personA));
            if (pairMatch) {
                return true;
            }
        }
        return false;
    }

    private static List<UUID> collectLosersToFinalist(
        List<MatchNode> matches,
        UUID finalistId,
        int maxMainRound,
        BracketOptions opts
    ) {
        List<UUID> losers = new ArrayList<>(maxMainRound - 1);
        for (int r = 1; r < maxMainRound; r++) {
            final int round = r;
            MatchNode wonMatch = matches.stream()
                .filter(m -> m.getSection() == BracketSection.MAIN
                    && m.getRoundNumber() == round
                    && Objects.equals(m.getWinnerPersonId(), finalistId))
                .findFirst()
                .orElse(null);
            losers.add(wonMatch != null ? eligibleLoser(wonMatch, opts) : null);
        }
        return losers;
    }

    private static UUID eligibleLoser(MatchNode match, BracketOptions opts) {
        if (match == null || !"COMPLETED".equals(match.getStatus())) {
            return null;
        }
        if (match.isLoserDq() && !opts.dqDropsToLosers()) {
            return null;
        }
        return match.getLoserPersonId();
    }

    private static void assignOrBye(MatchNode target, int slot, UUID personId) {
        if (personId != null) {
            target.assignSlot(slot, personId);
        } else {
            target.markSlotBye(slot);
        }
    }

    private static MatchNode findByIdentifier(List<MatchNode> matches, String identifier) {
        return matches.stream()
            .filter(m -> identifier.equals(m.getMatchIdentifier()))
            .findFirst()
            .orElse(null);
    }

    public static AdvancementOutcome computeOutcome(List<MatchNode> matches, BracketOptions opts) {
        List<PlacementResult> placements = new ArrayList<>();
        int maxMainRound = matches.stream()
            .filter(m -> m.getSection() == BracketSection.MAIN)
            .mapToInt(MatchNode::getRoundNumber)
            .max()
            .orElse(1);

        MatchNode mainFinal = matches.stream()
            .filter(m -> m.getSection() == BracketSection.MAIN && m.getRoundNumber() == maxMainRound)
            .findFirst()
            .orElse(null);

        RepechageVariant variant = opts.repechageVariant() != null
            ? opts.repechageVariant()
            : RepechageVariant.TRUE_SECOND_BRAZILIAN;

        if (mainFinal != null && "COMPLETED".equals(mainFinal.getStatus())) {
            placements.add(new PlacementResult(1, mainFinal.getWinnerPersonId(), "1st Place"));
        }

        if (variant == RepechageVariant.TRUE_SECOND_BRAZILIAN) {
            MatchNode trueSecond = findByIdentifier(matches, "TRUE-2ND");
            MatchNode repFinal = findByIdentifier(matches, "REP-FINAL");

            if (trueSecond != null && "COMPLETED".equals(trueSecond.getStatus())) {
                placements.add(new PlacementResult(2, trueSecond.getWinnerPersonId(), "2nd Place (True 2nd)"));
                if (trueSecond.getLoserPersonId() != null) {
                    placements.add(new PlacementResult(3, trueSecond.getLoserPersonId(), "3rd Place"));
                }
            } else if (trueSecond != null && "SKIPPED".equals(trueSecond.getStatus()) && mainFinal != null && "COMPLETED".equals(mainFinal.getStatus())) {
                if (mainFinal.getLoserPersonId() != null) {
                    placements.add(new PlacementResult(2, mainFinal.getLoserPersonId(), "2nd Place"));
                }
                UUID repWinner = repFinal != null
                    ? repFinal.getWinnerPersonId()
                    : matches.stream()
                        .filter(m -> m.getSection() == BracketSection.MAIN && m.getRoundNumber() == 1 && "COMPLETED".equals(m.getStatus()))
                        .map(m -> eligibleLoser(m, opts))
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse(null);
                if (repWinner != null && !Objects.equals(repWinner, mainFinal.getLoserPersonId())) {
                    placements.add(new PlacementResult(3, repWinner, "3rd Place"));
                }
            }

            if (repFinal != null && "COMPLETED".equals(repFinal.getStatus()) && repFinal.getLoserPersonId() != null) {
                placements.add(new PlacementResult(4, repFinal.getLoserPersonId(), "4th Place"));
            }
        } else {
            // WKF or IJF variants
            if (mainFinal != null && "COMPLETED".equals(mainFinal.getStatus()) && mainFinal.getLoserPersonId() != null) {
                placements.add(new PlacementResult(2, mainFinal.getLoserPersonId(), "2nd Place"));
            }
            MatchNode bronzePlayoff = findByIdentifier(matches, "BRONZE-1");
            if (bronzePlayoff != null) {
                if ("COMPLETED".equals(bronzePlayoff.getStatus()) || "BYE".equals(bronzePlayoff.getStatus())) {
                    if (bronzePlayoff.getWinnerPersonId() != null) {
                        placements.add(new PlacementResult(3, bronzePlayoff.getWinnerPersonId(), "3rd Place"));
                    }
                    if (bronzePlayoff.getLoserPersonId() != null) {
                        placements.add(new PlacementResult(4, bronzePlayoff.getLoserPersonId(), "4th Place"));
                    }
                }
            } else if (opts.bronzePolicy() == BronzePolicy.DUAL_BRONZE) {
                // Find terminal repechage finals (last round of REPECHAGE)
                int maxRepRound = matches.stream()
                    .filter(m -> m.getSection() == BracketSection.REPECHAGE)
                    .mapToInt(MatchNode::getRoundNumber)
                    .max()
                    .orElse(0);
                if (maxRepRound > 0) {
                    for (MatchNode rm : matches) {
                        if (rm.getSection() == BracketSection.REPECHAGE
                            && rm.getRoundNumber() == maxRepRound
                            && ("COMPLETED".equals(rm.getStatus()) || "BYE".equals(rm.getStatus()))
                            && rm.getWinnerPersonId() != null) {
                            placements.add(new PlacementResult(3, rm.getWinnerPersonId(), "3rd Place (Dual Bronze)"));
                        }
                    }
                } else if (maxMainRound >= 2) {
                    // N=4 WKF dual bronze: both SF losers
                    for (MatchNode sf : matches) {
                        if (sf.getSection() == BracketSection.MAIN && sf.getRoundNumber() == maxMainRound - 1
                            && "COMPLETED".equals(sf.getStatus()) && sf.getLoserPersonId() != null) {
                            placements.add(new PlacementResult(3, sf.getLoserPersonId(), "3rd Place (Dual Bronze)"));
                        }
                    }
                }
            }
        }

        boolean allTerminal = matches.stream().allMatch(MatchNode::isTerminal);
        return new AdvancementOutcome(matches, placements, allTerminal);
    }
}
