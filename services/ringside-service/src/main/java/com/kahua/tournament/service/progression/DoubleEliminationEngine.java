package com.kahua.tournament.service.progression;

import com.kahua.tournament.service.progression.ProgressionModels.*;
import static com.kahua.tournament.service.progression.ProgressionModels.*;

import java.util.*;

/**
 * Pure deterministic Double Elimination engine:
 * - Linked Winners Bracket (WB) & Losers Bracket (LB) with cross-seeding to avoid immediate rematches.
 * - Handles arbitrary N >= 2 including Round-1 BYE cascading into LB (N = 3, 5, 6, 7, etc.).
 * - Configurable Grand Finals Reset (TRUE_DOUBLE_ELIMINATION: GF2 staged if LB champ beats WB champ
 *   in GF1, auto-skipped if WB champ wins GF1; SINGLE_GRAND_FINALS: no GF2).
 * - Configurable dqDropsToLosers (false by default: disciplinary DQ eliminates athlete immediately).
 * - 3rd place = LB Final loser; 4th place = LB Semifinal loser.
 */
public final class DoubleEliminationEngine {

    private DoubleEliminationEngine() {}

    public static List<MatchNode> generate(List<CompetitorRef> round1Slots, BracketOptions options) {
        if (round1Slots == null || round1Slots.size() < 2) {
            return List.of();
        }
        long realCount = round1Slots.stream().filter(Objects::nonNull).count();
        if (realCount < 2) {
            return List.of();
        }
        BracketOptions opts = options != null ? options : BracketOptions.defaults("DOUBLE_ELIMINATION");
        int slotCount = round1Slots.size();
        int k = log2(slotCount);

        List<MatchNode> allMatches = new ArrayList<>();
        Map<UUID, MatchNode> byId = new LinkedHashMap<>();
        int matchOrder = 1;

        // Special case: N = 2 (k = 1)
        if (k == 1) {
            CompetitorRef c1 = round1Slots.get(0);
            CompetitorRef c2 = round1Slots.get(1);
            MatchNode wbFinal = new MatchNode(UUID.randomUUID(), BracketSection.WINNERS, "WB Final", 1, 1, matchOrder++, "WB-R1-M1");
            wbFinal.setCompetitor1PersonId(c1.personId());
            wbFinal.setCompetitor2PersonId(c2.personId());
            wbFinal.setStatus("STAGED");

            MatchNode gf1 = new MatchNode(UUID.randomUUID(), BracketSection.GRAND_FINALS, "Grand Finals", 2, 1, matchOrder++, "GF-1");
            gf1.setParentMatch1Id(wbFinal.getId());
            gf1.setParentMatch2Id(wbFinal.getId());
            gf1.setPlaceholder1Label("Winner of WB Final");
            gf1.setPlaceholder2Label("Loser of WB Final");
            wbFinal.setNextMatchId(gf1.getId());
            wbFinal.setNextMatchSlot(1);
            wbFinal.setLoserNextMatchId(gf1.getId());
            wbFinal.setLoserNextMatchSlot(2);

            allMatches.add(wbFinal);
            allMatches.add(gf1);
            if (opts.grandFinalsReset()) {
                MatchNode gf2 = new MatchNode(UUID.randomUUID(), BracketSection.GRAND_FINALS, "Grand Finals Reset", 3, 1, matchOrder, "GF-2");
                gf2.setParentMatch1Id(gf1.getId());
                gf2.setPlaceholder1Label("WB Champion (if reset)");
                gf2.setPlaceholder2Label("LB Champion (if reset)");
                gf1.setNextMatchId(gf2.getId());
                gf1.setNextMatchSlot(1);
                allMatches.add(gf2);
            }
            return allMatches;
        }

        // 1. Build Winners Bracket (rounds 1..k)
        List<List<MatchNode>> wbRounds = new ArrayList<>(k);
        List<MatchNode> wbR1 = new ArrayList<>(slotCount / 2);
        int pos = 1;
        for (int i = 0; i < slotCount; i += 2) {
            CompetitorRef c1 = round1Slots.get(i);
            CompetitorRef c2 = round1Slots.get(i + 1);
            boolean isBye = (c1 == null || c2 == null);
            UUID winnerId = isBye ? (c1 != null ? c1.personId() : (c2 != null ? c2.personId() : null)) : null;

            MatchNode m = new MatchNode(
                UUID.randomUUID(),
                BracketSection.WINNERS,
                wbRoundLabel(1, k),
                1,
                pos,
                matchOrder++,
                "WB-R1-M" + pos
            );
            m.setCompetitor1PersonId(c1 != null ? c1.personId() : null);
            m.setCompetitor2PersonId(c2 != null ? c2.personId() : null);
            m.setSlot1Bye(c1 == null);
            m.setSlot2Bye(c2 == null);
            m.setWinnerPersonId(winnerId);
            m.setStatus(isBye ? "BYE" : "STAGED");
            wbR1.add(m);
            allMatches.add(m);
            byId.put(m.getId(), m);
            pos++;
        }
        wbRounds.add(wbR1);

        List<MatchNode> prevWb = wbR1;
        for (int r = 2; r <= k; r++) {
            List<MatchNode> currWb = new ArrayList<>(prevWb.size() / 2);
            pos = 1;
            for (int i = 0; i < prevWb.size(); i += 2) {
                MatchNode pm1 = prevWb.get(i);
                MatchNode pm2 = prevWb.get(i + 1);
                MatchNode m = new MatchNode(
                    UUID.randomUUID(),
                    BracketSection.WINNERS,
                    wbRoundLabel(r, k),
                    r,
                    pos,
                    matchOrder++,
                    "WB-R" + r + "-M" + pos
                );
                m.setParentMatch1Id(pm1.getId());
                m.setParentMatch2Id(pm2.getId());
                m.setPlaceholder1Label("Winner of " + pm1.getMatchIdentifier());
                m.setPlaceholder2Label("Winner of " + pm2.getMatchIdentifier());

                pm1.setNextMatchId(m.getId());
                pm1.setNextMatchSlot(1);
                pm2.setNextMatchId(m.getId());
                pm2.setNextMatchSlot(2);

                if (pm1.getWinnerPersonId() != null) m.setCompetitor1PersonId(pm1.getWinnerPersonId());
                if (pm2.getWinnerPersonId() != null) m.setCompetitor2PersonId(pm2.getWinnerPersonId());
                if (m.getCompetitor1PersonId() != null && m.getCompetitor2PersonId() != null) {
                    m.setStatus("STAGED");
                }

                currWb.add(m);
                allMatches.add(m);
                byId.put(m.getId(), m);
                pos++;
            }
            wbRounds.add(currWb);
            prevWb = currWb;
        }

        // 2. Build Losers Bracket (2 * (k - 1) rounds)
        int lbTotalRounds = 2 * (k - 1);
        List<List<MatchNode>> lbRounds = new ArrayList<>(lbTotalRounds);

        // LB Round 1: receives pairs of losers from WB Round 1
        List<MatchNode> lbR1 = new ArrayList<>(wbR1.size() / 2);
        pos = 1;
        for (int i = 0; i < wbR1.size(); i += 2) {
            MatchNode wb1 = wbR1.get(i);
            MatchNode wb2 = wbR1.get(i + 1);
            MatchNode lb = new MatchNode(
                UUID.randomUUID(),
                BracketSection.LOSERS,
                lbRoundLabel(1, lbTotalRounds),
                1,
                pos,
                matchOrder++,
                "LB-R1-M" + pos
            );
            lb.setParentMatch1Id(wb1.getId());
            lb.setParentMatch2Id(wb2.getId());
            lb.setPlaceholder1Label("Loser of " + wb1.getMatchIdentifier());
            lb.setPlaceholder2Label("Loser of " + wb2.getMatchIdentifier());

            wb1.setLoserNextMatchId(lb.getId());
            wb1.setLoserNextMatchSlot(1);
            wb2.setLoserNextMatchId(lb.getId());
            wb2.setLoserNextMatchSlot(2);

            if ("BYE".equals(wb1.getStatus())) {
                lb.setSlot1Bye(true);
            }
            if ("BYE".equals(wb2.getStatus())) {
                lb.setSlot2Bye(true);
            }

            lbR1.add(lb);
            allMatches.add(lb);
            byId.put(lb.getId(), lb);
            pos++;
        }
        lbRounds.add(lbR1);

        // LB Rounds 2..lbTotalRounds
        List<MatchNode> prevLb = lbR1;
        for (int lbR = 2; lbR <= lbTotalRounds; lbR++) {
            List<MatchNode> currLb = new ArrayList<>();
            if (lbR % 2 == 0) {
                // Even LB round: prevLb winners vs WB round (lbR/2 + 1) losers (cross-seeded in reverse)
                int wbRoundIndex = lbR / 2; // 0-indexed: wbRounds.get(1) = WB-R2
                List<MatchNode> wbDropRound = wbRounds.get(wbRoundIndex);
                int count = prevLb.size();
                for (int idx = 0; idx < count; idx++) {
                    MatchNode lbFeeder = prevLb.get(idx);
                    // Cross-seed WB losers in reverse order to avoid immediate rematches
                    MatchNode wbFeeder = wbDropRound.get(count - 1 - idx);
                    MatchNode lb = new MatchNode(
                        UUID.randomUUID(),
                        BracketSection.LOSERS,
                        lbRoundLabel(lbR, lbTotalRounds),
                        lbR,
                        idx + 1,
                        matchOrder++,
                        "LB-R" + lbR + "-M" + (idx + 1)
                    );
                    lb.setParentMatch1Id(lbFeeder.getId());
                    lb.setParentMatch2Id(wbFeeder.getId());
                    lb.setPlaceholder1Label("Winner of " + lbFeeder.getMatchIdentifier());
                    lb.setPlaceholder2Label("Loser of " + wbFeeder.getMatchIdentifier());

                    lbFeeder.setNextMatchId(lb.getId());
                    lbFeeder.setNextMatchSlot(1);
                    wbFeeder.setLoserNextMatchId(lb.getId());
                    wbFeeder.setLoserNextMatchSlot(2);

                    currLb.add(lb);
                    allMatches.add(lb);
                    byId.put(lb.getId(), lb);
                }
            } else {
                // Odd LB round >= 3: consolidation of pairs of prevLb winners
                int count = prevLb.size() / 2;
                for (int idx = 0; idx < count; idx++) {
                    MatchNode f1 = prevLb.get(idx * 2);
                    MatchNode f2 = prevLb.get(idx * 2 + 1);
                    MatchNode lb = new MatchNode(
                        UUID.randomUUID(),
                        BracketSection.LOSERS,
                        lbRoundLabel(lbR, lbTotalRounds),
                        lbR,
                        idx + 1,
                        matchOrder++,
                        "LB-R" + lbR + "-M" + (idx + 1)
                    );
                    lb.setParentMatch1Id(f1.getId());
                    lb.setParentMatch2Id(f2.getId());
                    lb.setPlaceholder1Label("Winner of " + f1.getMatchIdentifier());
                    lb.setPlaceholder2Label("Winner of " + f2.getMatchIdentifier());

                    f1.setNextMatchId(lb.getId());
                    f1.setNextMatchSlot(1);
                    f2.setNextMatchId(lb.getId());
                    f2.setNextMatchSlot(2);

                    currLb.add(lb);
                    allMatches.add(lb);
                    byId.put(lb.getId(), lb);
                }
            }
            lbRounds.add(currLb);
            prevLb = currLb;
        }

        // 3. Grand Finals (GF-1 and conditional GF-2)
        MatchNode wbFinal = wbRounds.get(k - 1).get(0);
        MatchNode lbFinal = lbRounds.get(lbTotalRounds - 1).get(0);

        MatchNode gf1 = new MatchNode(
            UUID.randomUUID(),
            BracketSection.GRAND_FINALS,
            "Grand Finals",
            k + 1,
            1,
            matchOrder++,
            "GF-1"
        );
        gf1.setParentMatch1Id(wbFinal.getId());
        gf1.setParentMatch2Id(lbFinal.getId());
        gf1.setPlaceholder1Label("Winner of WB Final");
        gf1.setPlaceholder2Label("Winner of LB Final");

        wbFinal.setNextMatchId(gf1.getId());
        wbFinal.setNextMatchSlot(1);
        lbFinal.setNextMatchId(gf1.getId());
        lbFinal.setNextMatchSlot(2);

        allMatches.add(gf1);
        byId.put(gf1.getId(), gf1);

        if (opts.grandFinalsReset()) {
            MatchNode gf2 = new MatchNode(
                UUID.randomUUID(),
                BracketSection.GRAND_FINALS,
                "Grand Finals Reset",
                k + 2,
                1,
                matchOrder,
                "GF-2"
            );
            gf2.setParentMatch1Id(gf1.getId());
            gf2.setPlaceholder1Label("WB Champion (if reset)");
            gf2.setPlaceholder2Label("LB Champion (if reset)");
            gf1.setNextMatchId(gf2.getId());
            gf1.setNextMatchSlot(1);

            allMatches.add(gf2);
            byId.put(gf2.getId(), gf2);
        }

        // 4. Cascade any initial BYE vs BYE matches in LB Round 1 (e.g. N=5)
        for (MatchNode lb1 : lbR1) {
            resolveByeCascade(lb1, byId);
        }

        return allMatches;
    }

    public static AdvancementOutcome advance(
        List<MatchNode> matches,
        MatchFinalizationInput input,
        BracketOptions options
    ) {
        BracketOptions opts = options != null ? options : BracketOptions.defaults("DOUBLE_ELIMINATION");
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

        // Special Grand Finals Reset logic for GF-1
        if ("GF-1".equals(match.getMatchIdentifier())) {
            MatchNode gf2 = matches.stream()
                .filter(m -> "GF-2".equals(m.getMatchIdentifier()))
                .findFirst()
                .orElse(null);

            if (gf2 != null && opts.grandFinalsReset()) {
                boolean wbChampWon = Objects.equals(input.winnerPersonId(), match.getCompetitor1PersonId());
                if (wbChampWon) {
                    // WB Champion won GF-1 undefeated -> GF-2 is auto-skipped
                    gf2.setStatus("SKIPPED");
                } else {
                    // LB Champion defeated WB Champion in GF-1 -> Stage GF-2 Reset!
                    // Check if WB Champ was DQ'd with dqDropsToLosers == false
                    if (input.isDq() && !opts.dqDropsToLosers()) {
                        gf2.setStatus("SKIPPED");
                    } else {
                        gf2.setCompetitor1PersonId(match.getCompetitor1PersonId());
                        gf2.setCompetitor2PersonId(match.getCompetitor2PersonId());
                        gf2.setStatus("STAGED");
                    }
                }
            }
            return computeOutcome(matches, opts);
        }

        // GF-2 completion finishes tournament directly
        if ("GF-2".equals(match.getMatchIdentifier())) {
            return computeOutcome(matches, opts);
        }

        // Standard WB / LB routing
        if (match.getNextMatchId() != null) {
            MatchNode next = byId.get(match.getNextMatchId());
            if (next != null) {
                next.assignSlot(match.getNextMatchSlot(), input.winnerPersonId());
                resolveByeCascade(next, byId);
            }
        }

        if (match.getLoserNextMatchId() != null) {
            MatchNode loserNext = byId.get(match.getLoserNextMatchId());
            if (loserNext != null) {
                boolean dropLoser = loserId != null && (!input.isDq() || opts.dqDropsToLosers());
                if (dropLoser) {
                    loserNext.assignSlot(match.getLoserNextMatchSlot(), loserId);
                } else {
                    loserNext.markSlotBye(match.getLoserNextMatchSlot());
                }
                resolveByeCascade(loserNext, byId);
            }
        }

        return computeOutcome(matches, opts);
    }

    public static AdvancementOutcome computeOutcome(List<MatchNode> matches, BracketOptions opts) {
        List<PlacementResult> placements = new ArrayList<>();

        MatchNode gf1 = matches.stream()
            .filter(m -> "GF-1".equals(m.getMatchIdentifier()))
            .findFirst()
            .orElse(null);
        MatchNode gf2 = matches.stream()
            .filter(m -> "GF-2".equals(m.getMatchIdentifier()))
            .findFirst()
            .orElse(null);

        boolean divisionComplete = false;
        if (gf2 != null && "COMPLETED".equals(gf2.getStatus())) {
            placements.add(new PlacementResult(1, gf2.getWinnerPersonId(), "1st Place"));
            if (gf2.getLoserPersonId() != null) {
                placements.add(new PlacementResult(2, gf2.getLoserPersonId(), "2nd Place"));
            }
            divisionComplete = true;
        } else if (gf1 != null && "COMPLETED".equals(gf1.getStatus()) && (gf2 == null || "SKIPPED".equals(gf2.getStatus()) || "CANCELED".equals(gf2.getStatus()))) {
            placements.add(new PlacementResult(1, gf1.getWinnerPersonId(), "1st Place"));
            if (gf1.getLoserPersonId() != null) {
                placements.add(new PlacementResult(2, gf1.getLoserPersonId(), "2nd Place"));
            }
            divisionComplete = true;
        }

        // 3rd Place = LB Final loser; 4th Place = LB Semifinal loser
        int maxLbRound = matches.stream()
            .filter(m -> m.getSection() == BracketSection.LOSERS)
            .mapToInt(MatchNode::getRoundNumber)
            .max()
            .orElse(0);

        if (maxLbRound >= 1) {
            MatchNode lbFinal = matches.stream()
                .filter(m -> m.getSection() == BracketSection.LOSERS && m.getRoundNumber() == maxLbRound)
                .findFirst()
                .orElse(null);
            if (lbFinal != null && "COMPLETED".equals(lbFinal.getStatus()) && lbFinal.getLoserPersonId() != null) {
                placements.add(new PlacementResult(3, lbFinal.getLoserPersonId(), "3rd Place"));
            }
        }
        if (maxLbRound >= 2) {
            List<MatchNode> lbSemis = matches.stream()
                .filter(m -> m.getSection() == BracketSection.LOSERS && m.getRoundNumber() == maxLbRound - 1)
                .toList();
            for (MatchNode lbSemi : lbSemis) {
                if ("COMPLETED".equals(lbSemi.getStatus()) && lbSemi.getLoserPersonId() != null) {
                    placements.add(new PlacementResult(4, lbSemi.getLoserPersonId(), "4th Place"));
                }
            }
        }

        return new AdvancementOutcome(matches, placements, divisionComplete);
    }

    private static String wbRoundLabel(int round, int totalWbRounds) {
        if (round == totalWbRounds) return "WB Final";
        if (round == totalWbRounds - 1) return "WB Semifinal";
        if (round == totalWbRounds - 2) return "WB Quarterfinal";
        return "WB Round " + round;
    }

    private static String lbRoundLabel(int lbRound, int totalLbRounds) {
        if (lbRound == totalLbRounds) return "LB Final";
        if (lbRound == totalLbRounds - 1 && totalLbRounds >= 2) return "LB Semifinal";
        return "LB Round " + lbRound;
    }
}
