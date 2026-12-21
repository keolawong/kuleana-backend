package com.kahua.tournament.service.progression;

import com.kahua.tournament.service.progression.ProgressionModels.*;
import static com.kahua.tournament.service.progression.ProgressionModels.*;

import java.util.*;

/**
 * Pure deterministic Single Elimination bracket engine.
 * Supports power-of-2 main trees with Round-1 BYE propagation and
 * bronzePolicy (SINGLE_BRONZE_PLAYOFF via loser_next_match_id vs DUAL_BRONZE).
 */
public final class SingleEliminationEngine {

    private SingleEliminationEngine() {}

    public static List<MatchNode> generate(List<CompetitorRef> round1Slots, BracketOptions options) {
        if (round1Slots == null || round1Slots.size() < 2) {
            return List.of();
        }
        int slotCount = round1Slots.size();
        long realCount = round1Slots.stream().filter(Objects::nonNull).count();
        if (realCount < 2) {
            return List.of();
        }
        int totalRounds = log2(slotCount);
        BracketOptions opts = options != null ? options : BracketOptions.defaults("SINGLE_ELIMINATION");

        List<MatchNode> allMatches = new ArrayList<>();
        List<List<MatchNode>> rounds = new ArrayList<>(totalRounds);
        int matchOrder = 1;

        // Round 1
        List<MatchNode> r1 = new ArrayList<>(slotCount / 2);
        int pos = 1;
        for (int i = 0; i < slotCount; i += 2) {
            CompetitorRef c1 = round1Slots.get(i);
            CompetitorRef c2 = round1Slots.get(i + 1);
            boolean isBye = (c1 == null || c2 == null);
            UUID winnerId = isBye ? (c1 != null ? c1.personId() : (c2 != null ? c2.personId() : null)) : null;

            MatchNode m = new MatchNode(
                UUID.randomUUID(),
                BracketSection.MAIN,
                standardMainRoundLabel(1, totalRounds),
                1,
                pos,
                matchOrder++,
                "R1-M" + pos
            );
            m.setCompetitor1PersonId(c1 != null ? c1.personId() : null);
            m.setCompetitor2PersonId(c2 != null ? c2.personId() : null);
            m.setSlot1Bye(c1 == null);
            m.setSlot2Bye(c2 == null);
            m.setWinnerPersonId(winnerId);
            m.setStatus(isBye ? "BYE" : "STAGED");
            r1.add(m);
            allMatches.add(m);
            pos++;
        }
        rounds.add(r1);

        // Subsequent rounds 2..totalRounds
        List<MatchNode> prevRound = r1;
        for (int r = 2; r <= totalRounds; r++) {
            List<MatchNode> currRound = new ArrayList<>(prevRound.size() / 2);
            pos = 1;
            for (int i = 0; i < prevRound.size(); i += 2) {
                MatchNode pm1 = prevRound.get(i);
                MatchNode pm2 = prevRound.get(i + 1);

                MatchNode m = new MatchNode(
                    UUID.randomUUID(),
                    BracketSection.MAIN,
                    standardMainRoundLabel(r, totalRounds),
                    r,
                    pos,
                    matchOrder++,
                    "R" + r + "-M" + pos
                );
                m.setParentMatch1Id(pm1.getId());
                m.setParentMatch2Id(pm2.getId());
                m.setPlaceholder1Label("Winner of " + pm1.getMatchIdentifier());
                m.setPlaceholder2Label("Winner of " + pm2.getMatchIdentifier());

                pm1.setNextMatchId(m.getId());
                pm1.setNextMatchSlot(1);
                pm2.setNextMatchId(m.getId());
                pm2.setNextMatchSlot(2);

                if (pm1.getWinnerPersonId() != null) {
                    m.setCompetitor1PersonId(pm1.getWinnerPersonId());
                }
                if (pm2.getWinnerPersonId() != null) {
                    m.setCompetitor2PersonId(pm2.getWinnerPersonId());
                }
                if (m.getCompetitor1PersonId() != null && m.getCompetitor2PersonId() != null) {
                    m.setStatus("STAGED");
                }

                currRound.add(m);
                allMatches.add(m);
                pos++;
            }
            rounds.add(currRound);
            prevRound = currRound;
        }

        // Bronze Playoff (3rd/4th Place) when SINGLE_BRONZE_PLAYOFF and at least 4 real competitors
        if (opts.bronzePolicy() == BronzePolicy.SINGLE_BRONZE_PLAYOFF && totalRounds >= 2 && realCount >= 4) {
            List<MatchNode> semifinals = rounds.get(totalRounds - 2);
            if (semifinals.size() == 2) {
                MatchNode sf1 = semifinals.get(0);
                MatchNode sf2 = semifinals.get(1);
                MatchNode bronze = new MatchNode(
                    UUID.randomUUID(),
                    BracketSection.BRONZE,
                    "3rd / 4th Place",
                    totalRounds,
                    2,
                    matchOrder,
                    "BRONZE-1"
                );
                bronze.setParentMatch1Id(sf1.getId());
                bronze.setParentMatch2Id(sf2.getId());
                bronze.setPlaceholder1Label("Loser of Semifinal 1");
                bronze.setPlaceholder2Label("Loser of Semifinal 2");
                bronze.setStatus("PENDING");

                sf1.setLoserNextMatchId(bronze.getId());
                sf1.setLoserNextMatchSlot(1);
                sf2.setLoserNextMatchId(bronze.getId());
                sf2.setLoserNextMatchSlot(2);

                allMatches.add(bronze);
            }
        }

        return allMatches;
    }

    public static AdvancementOutcome advance(
        List<MatchNode> matches,
        MatchFinalizationInput input,
        BracketOptions options
    ) {
        BracketOptions opts = options != null ? options : BracketOptions.defaults("SINGLE_ELIMINATION");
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

        // Route winner
        if (match.getNextMatchId() != null) {
            MatchNode next = byId.get(match.getNextMatchId());
            if (next != null) {
                next.assignSlot(match.getNextMatchSlot(), input.winnerPersonId());
                resolveByeCascade(next, byId);
            }
        }

        // Route loser (e.g. Semifinal -> 3rd/4th Place match)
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
        int maxMainRound = matches.stream()
            .filter(m -> m.getSection() == BracketSection.MAIN)
            .mapToInt(MatchNode::getRoundNumber)
            .max()
            .orElse(1);

        MatchNode finalMatch = matches.stream()
            .filter(m -> m.getSection() == BracketSection.MAIN && m.getRoundNumber() == maxMainRound)
            .findFirst()
            .orElse(null);

        MatchNode bronzeMatch = matches.stream()
            .filter(m -> m.getSection() == BracketSection.BRONZE)
            .findFirst()
            .orElse(null);

        if (finalMatch != null && "COMPLETED".equals(finalMatch.getStatus())) {
            if (finalMatch.getWinnerPersonId() != null) {
                placements.add(new PlacementResult(1, finalMatch.getWinnerPersonId(), "1st Place"));
            }
            if (finalMatch.getLoserPersonId() != null) {
                placements.add(new PlacementResult(2, finalMatch.getLoserPersonId(), "2nd Place"));
            }
        }

        if (opts.bronzePolicy() == BronzePolicy.SINGLE_BRONZE_PLAYOFF) {
            if (bronzeMatch != null) {
                if ("COMPLETED".equals(bronzeMatch.getStatus()) || "BYE".equals(bronzeMatch.getStatus())) {
                    if (bronzeMatch.getWinnerPersonId() != null) {
                        placements.add(new PlacementResult(3, bronzeMatch.getWinnerPersonId(), "3rd Place"));
                    }
                    if (bronzeMatch.getLoserPersonId() != null) {
                        placements.add(new PlacementResult(4, bronzeMatch.getLoserPersonId(), "4th Place"));
                    }
                }
            } else if (maxMainRound >= 2) {
                // N = 3 case: single non-BYE semifinal loser claims 3rd place
                List<MatchNode> semis = matches.stream()
                    .filter(m -> m.getSection() == BracketSection.MAIN && m.getRoundNumber() == maxMainRound - 1)
                    .toList();
                for (MatchNode sf : semis) {
                    if ("COMPLETED".equals(sf.getStatus()) && sf.getLoserPersonId() != null) {
                        placements.add(new PlacementResult(3, sf.getLoserPersonId(), "3rd Place"));
                    }
                }
            }
        } else if (opts.bronzePolicy() == BronzePolicy.DUAL_BRONZE && maxMainRound >= 2) {
            List<MatchNode> semis = matches.stream()
                .filter(m -> m.getSection() == BracketSection.MAIN && m.getRoundNumber() == maxMainRound - 1)
                .toList();
            for (MatchNode sf : semis) {
                if ("COMPLETED".equals(sf.getStatus()) && sf.getLoserPersonId() != null) {
                    placements.add(new PlacementResult(3, sf.getLoserPersonId(), "3rd Place (Dual Bronze)"));
                }
            }
        }

        boolean finalDone = finalMatch != null && finalMatch.isTerminal();
        boolean bronzeDone = bronzeMatch == null || bronzeMatch.isTerminal();
        return new AdvancementOutcome(matches, placements, finalDone && bronzeDone);
    }
}
