package com.kahua.tournament.service.progression;

import com.kahua.tournament.service.progression.ProgressionModels.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Pure deterministic GROUP progression engine supporting:
 * - INDIVIDUAL_HEAT (1-at-a-Time multi-attempt with BEST_ATTEMPT / CUMULATIVE aggregation,
 *   ASC / DESC rank order, DNF/DNS/DQ strictly below valid finishers, and tie-breaker chain).
 * - ROUND_ROBIN (head-to-head pool using circle method, configurable W/D/L points,
 *   head-to-head + differential + points-for + points-against tie-breaker chain).
 * - Optional advanceTopK Group-to-Bracket seeding selection.
 */
public final class GroupProgressionEngine {

    private GroupProgressionEngine() {}

    public record AttemptRecord(
        UUID personId,
        int attemptNumber,
        Double rawScore,
        Double adjustedScore,
        Long rawTimeMs,
        Long adjustedTimeMs,
        int penaltyCount,
        String status, // COMPLETED, DNF, DNS, DQ, UP_NOW, ON_DECK, IN_THE_HOLE, HOLDING, PENDING
        Integer declaredCount,
        Integer completedCount,
        Double completionPct,
        Integer tieBreakVotes
    ) {
        public AttemptRecord(
            UUID personId,
            int attemptNumber,
            Double rawScore,
            Double adjustedScore,
            Long rawTimeMs,
            Long adjustedTimeMs,
            int penaltyCount,
            String status
        ) {
            this(personId, attemptNumber, rawScore, adjustedScore, rawTimeMs, adjustedTimeMs, penaltyCount, status, null, null, null, null);
        }
    }

    public record RoundRobinMatchResult(
        UUID competitor1PersonId,
        UUID competitor2PersonId,
        UUID winnerPersonId,
        boolean draw,
        double score1,
        double score2,
        boolean completed
    ) {}

    public record StandingRow(
        int rank,
        boolean tied,
        UUID personId,
        String fullName,
        String publicDisplayName,
        String clubOrTeam,
        int seed,
        String queueStatus,
        int attemptsCompleted,
        int maxAttempts,
        Double bestOrTotalScore,
        Long bestOrTotalTimeMs,
        int totalPenalties,
        Double deltaToFirstScore,
        Long deltaToFirstTimeMs,
        int wins,
        int draws,
        int losses,
        double matchPoints,
        double pointsFor,
        double pointsAgainst,
        double differential,
        String finishStatus, // FINISHED, DNF, DNS, DQ, PENDING
        int declaredCount,
        int completedCount,
        double completionPct,
        int tieBreakVotes,
        boolean needsJudgeVote
    ) {}

    /**
     * Generates MatchOrHeat nodes for GROUP divisions (INDIVIDUAL_HEAT or ROUND_ROBIN).
     */
    public static List<MatchNode> generate(List<CompetitorRef> competitors, GroupOptions options) {
        if (competitors == null || competitors.isEmpty()) {
            return List.of();
        }
        GroupOptions opts = options != null ? options : GroupOptions.defaults(GroupSubMode.INDIVIDUAL_HEAT, RankOrder.DESC);
        if (opts.groupSubMode() == GroupSubMode.ROUND_ROBIN) {
            return generateRoundRobin(competitors);
        }
        return generateIndividualHeats(competitors, Math.max(1, opts.maxAttempts()));
    }

    private static List<MatchNode> generateIndividualHeats(List<CompetitorRef> competitors, int maxAttempts) {
        List<MatchNode> heats = new ArrayList<>(competitors.size() * maxAttempts);
        int matchOrder = 1;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            String roundLabel = maxAttempts > 1 ? "Attempt " + attempt : "Heat";
            int pos = 1;
            for (CompetitorRef comp : competitors) {
                MatchNode node = new MatchNode(
                    UUID.randomUUID(),
                    BracketSection.GROUP_HEAT,
                    roundLabel,
                    attempt,
                    pos,
                    matchOrder++,
                    "HEAT-A" + attempt + "-C" + pos
                );
                node.setCompetitor1PersonId(comp.personId());
                node.setAttemptNumber(attempt);
                node.setStatus(matchOrder == 2 ? "STAGED" : "PENDING");
                heats.add(node);
                pos++;
            }
        }
        return heats;
    }

    /**
     * Standard Berger/Circle method round-robin schedule so every pair meets exactly once.
     */
    private static List<MatchNode> generateRoundRobin(List<CompetitorRef> competitors) {
        if (competitors.size() < 2) {
            return List.of();
        }
        List<CompetitorRef> ring = new ArrayList<>(competitors);
        if (ring.size() % 2 == 1) {
            ring.add(null); // Bye slot for odd competitor count
        }
        int n = ring.size();
        int numRounds = n - 1;
        int half = n / 2;

        List<MatchNode> matches = new ArrayList<>();
        int matchOrder = 1;

        for (int r = 1; r <= numRounds; r++) {
            int pos = 1;
            for (int i = 0; i < half; i++) {
                CompetitorRef c1 = ring.get(i);
                CompetitorRef c2 = ring.get(n - 1 - i);
                if (c1 == null || c2 == null) {
                    continue; // Skip round-robin bye
                }
                MatchNode m = new MatchNode(
                    UUID.randomUUID(),
                    BracketSection.ROUND_ROBIN,
                    "Pool Round " + r,
                    r,
                    pos,
                    matchOrder++,
                    "RR-R" + r + "-M" + pos
                );
                m.setCompetitor1PersonId(c1.personId());
                m.setCompetitor2PersonId(c2.personId());
                m.setStatus("STAGED");
                matches.add(m);
                pos++;
            }
            // Rotate all except index 0
            CompetitorRef last = ring.remove(n - 1);
            ring.add(1, last);
        }
        return matches;
    }

    /**
     * Computes live standings for INDIVIDUAL_HEAT (TIME_ONLY, SCORE_ONLY, POINTS, PANEL_JUDGED).
     * DNF/DNS/DQ are strictly ranked below all valid finishers.
     */
    public static List<StandingRow> calculateIndividualStandings(
        List<CompetitorRef> competitors,
        List<AttemptRecord> attempts,
        GroupOptions options
    ) {
        GroupOptions opts = options != null ? options : GroupOptions.defaults(GroupSubMode.INDIVIDUAL_HEAT, RankOrder.DESC);
        Map<UUID, List<AttemptRecord>> byPerson = new HashMap<>();
        if (attempts != null) {
            for (AttemptRecord ar : attempts) {
                byPerson.computeIfAbsent(ar.personId(), k -> new ArrayList<>()).add(ar);
            }
        }

        boolean isTimeBased = attempts != null && attempts.stream()
            .anyMatch(a -> a.adjustedTimeMs() != null || a.rawTimeMs() != null);
        RankOrder order = opts.rankOrder() != null ? opts.rankOrder() : (isTimeBased ? RankOrder.ASC : RankOrder.DESC);
        List<String> tieBreakers = opts.tieBreakers() != null ? opts.tieBreakers() : List.of("NEXT_BEST_ATTEMPT", "FEWEST_PENALTIES");

        record CandidateMetric(
            CompetitorRef comp,
            boolean validFinisher,
            String finishStatus,
            String queueStatus,
            int attemptsCompleted,
            Double primaryScore,
            Long primaryTimeMs,
            List<Double> sortedScores,
            List<Long> sortedTimesMs,
            int totalPenalties
        ) {}

        List<CandidateMetric> metrics = new ArrayList<>(competitors.size());
        for (CompetitorRef c : competitors) {
            List<AttemptRecord> personAttempts = byPerson.getOrDefault(c.personId(), List.of());
            List<AttemptRecord> completed = personAttempts.stream()
                .filter(a -> "COMPLETED".equalsIgnoreCase(a.status()))
                .toList();

            int totalPenalties = personAttempts.stream().mapToInt(AttemptRecord::penaltyCount).sum();
            String queueStatus = deriveQueueStatus(personAttempts, opts.maxAttempts());

            if (completed.isEmpty()) {
                String nonFinish = deriveNonFinishStatus(personAttempts);
                metrics.add(new CandidateMetric(c, false, nonFinish, queueStatus, 0, null, null, List.of(), List.of(), totalPenalties));
                continue;
            }

            if (isTimeBased) {
                List<Long> times = completed.stream()
                    .map(a -> a.adjustedTimeMs() != null ? a.adjustedTimeMs() : a.rawTimeMs())
                    .filter(Objects::nonNull)
                    .sorted(order == RankOrder.ASC ? Comparator.naturalOrder() : Comparator.reverseOrder())
                    .toList();
                Long primary = times.isEmpty() ? null : (
                    opts.attemptAggregation() == AttemptAggregation.CUMULATIVE
                        ? times.stream().mapToLong(Long::longValue).sum()
                        : times.get(0)
                );
                metrics.add(new CandidateMetric(c, primary != null, primary != null ? "FINISHED" : "PENDING", queueStatus, completed.size(), null, primary, List.of(), times, totalPenalties));
            } else {
                List<Double> scores = completed.stream()
                    .map(a -> a.adjustedScore() != null ? a.adjustedScore() : a.rawScore())
                    .filter(Objects::nonNull)
                    .sorted(order == RankOrder.ASC ? Comparator.naturalOrder() : Comparator.reverseOrder())
                    .toList();
                Double primary = scores.isEmpty() ? null : (
                    opts.attemptAggregation() == AttemptAggregation.CUMULATIVE
                        ? scores.stream().mapToDouble(Double::doubleValue).sum()
                        : scores.get(0)
                );
                metrics.add(new CandidateMetric(c, primary != null, primary != null ? "FINISHED" : "PENDING", queueStatus, completed.size(), primary, null, scores, List.of(), totalPenalties));
            }
        }

        Comparator<CandidateMetric> cmp = (a, b) -> {
            // Valid finishers always rank above non-finishers (DNF, DNS, DQ, PENDING)
            if (a.validFinisher() != b.validFinisher()) {
                return a.validFinisher() ? -1 : 1;
            }
            if (!a.validFinisher()) {
                int sCmp = Integer.compare(nonFinishOrder(a.finishStatus()), nonFinishOrder(b.finishStatus()));
                return sCmp != 0 ? sCmp : Integer.compare(a.comp().seed(), b.comp().seed());
            }

            int primaryCmp;
            if (isTimeBased) {
                primaryCmp = order == RankOrder.ASC
                    ? Long.compare(a.primaryTimeMs(), b.primaryTimeMs())
                    : Long.compare(b.primaryTimeMs(), a.primaryTimeMs());
            } else {
                primaryCmp = order == RankOrder.ASC
                    ? Double.compare(a.primaryScore(), b.primaryScore())
                    : Double.compare(b.primaryScore(), a.primaryScore());
            }
            if (primaryCmp != 0) return primaryCmp;

            // Tie-breaker chain
            for (String tb : tieBreakers) {
                if ("NEXT_BEST_ATTEMPT".equalsIgnoreCase(tb)) {
                    int maxLen = isTimeBased
                        ? Math.max(a.sortedTimesMs().size(), b.sortedTimesMs().size())
                        : Math.max(a.sortedScores().size(), b.sortedScores().size());
                    for (int i = 1; i < maxLen; i++) {
                        if (isTimeBased) {
                            Long tA = i < a.sortedTimesMs().size() ? a.sortedTimesMs().get(i) : null;
                            Long tB = i < b.sortedTimesMs().size() ? b.sortedTimesMs().get(i) : null;
                            if (tA == null && tB == null) continue;
                            if (tA == null) return 1;
                            if (tB == null) return -1;
                            int c = order == RankOrder.ASC ? Long.compare(tA, tB) : Long.compare(tB, tA);
                            if (c != 0) return c;
                        } else {
                            Double sA = i < a.sortedScores().size() ? a.sortedScores().get(i) : null;
                            Double sB = i < b.sortedScores().size() ? b.sortedScores().get(i) : null;
                            if (sA == null && sB == null) continue;
                            if (sA == null) return 1;
                            if (sB == null) return -1;
                            int c = order == RankOrder.ASC ? Double.compare(sA, sB) : Double.compare(sB, sA);
                            if (c != 0) return c;
                        }
                    }
                } else if ("FEWEST_PENALTIES".equalsIgnoreCase(tb)) {
                    int pCmp = Integer.compare(a.totalPenalties(), b.totalPenalties());
                    if (pCmp != 0) return pCmp;
                }
            }
            return 0;
        };

        metrics.sort(cmp.thenComparingInt(m -> m.comp().seed()));

        Double leaderScore = (!metrics.isEmpty() && metrics.get(0).validFinisher()) ? metrics.get(0).primaryScore() : null;
        Long leaderTimeMs = (!metrics.isEmpty() && metrics.get(0).validFinisher()) ? metrics.get(0).primaryTimeMs() : null;

        List<StandingRow> rows = new ArrayList<>(metrics.size());
        for (int i = 0; i < metrics.size(); i++) {
            CandidateMetric cur = metrics.get(i);
            boolean tiedWithPrev = i > 0 && cur.validFinisher() && metrics.get(i - 1).validFinisher()
                && cmp.compare(metrics.get(i - 1), cur) == 0;
            boolean tiedWithNext = i + 1 < metrics.size() && cur.validFinisher() && metrics.get(i + 1).validFinisher()
                && cmp.compare(cur, metrics.get(i + 1)) == 0;
            int rank = tiedWithPrev ? rows.get(i - 1).rank() : (i + 1);

            Double deltaScore = (cur.validFinisher() && leaderScore != null && cur.primaryScore() != null)
                ? cur.primaryScore() - leaderScore : null;
            Long deltaTimeMs = (cur.validFinisher() && leaderTimeMs != null && cur.primaryTimeMs() != null)
                ? cur.primaryTimeMs() - leaderTimeMs : null;

            rows.add(new StandingRow(
                rank,
                tiedWithPrev || tiedWithNext,
                cur.comp().personId(),
                cur.comp().fullName(),
                cur.comp().publicDisplayName(),
                cur.comp().clubOrTeam(),
                cur.comp().seed(),
                cur.queueStatus(),
                cur.attemptsCompleted(),
                Math.max(1, opts.maxAttempts()),
                cur.primaryScore(),
                cur.primaryTimeMs(),
                cur.totalPenalties(),
                deltaScore,
                deltaTimeMs,
                0, 0, 0, 0.0, 0.0, 0.0, 0.0,
                cur.finishStatus(),
                0, 0, 0.0, 0, false
            ));
        }

        return rows;
    }

    /**
     * Computes live standings for ROUND_ROBIN pools with configurable tie-breaker chain:
     * HEAD_TO_HEAD -> SCORE_DIFFERENTIAL -> POINTS_SCORED -> FEWEST_POINTS_ALLOWED -> MANUAL_PLAYOFF.
     */
    public static List<StandingRow> calculateRoundRobinStandings(
        List<CompetitorRef> competitors,
        List<RoundRobinMatchResult> results,
        GroupOptions options
    ) {
        GroupOptions opts = options != null ? options : GroupOptions.defaults(GroupSubMode.ROUND_ROBIN, RankOrder.DESC);
        List<String> tieBreakers = opts.tieBreakers() != null && !opts.tieBreakers().isEmpty()
            ? opts.tieBreakers()
            : List.of("HEAD_TO_HEAD", "SCORE_DIFFERENTIAL", "POINTS_SCORED", "FEWEST_POINTS_ALLOWED");

        final class Acc {
            final CompetitorRef comp;
            int wins, draws, losses, completedMatches;
            double matchPoints, pointsFor, pointsAgainst;
            Acc(CompetitorRef comp) { this.comp = comp; }
            double diff() { return pointsFor - pointsAgainst; }
        }

        Map<UUID, Acc> accMap = new LinkedHashMap<>();
        for (CompetitorRef c : competitors) {
            accMap.put(c.personId(), new Acc(c));
        }

        List<RoundRobinMatchResult> completedResults = new ArrayList<>();
        if (results != null) {
            for (RoundRobinMatchResult r : results) {
                if (!r.completed()) continue;
                completedResults.add(r);
                Acc a1 = accMap.get(r.competitor1PersonId());
                Acc a2 = accMap.get(r.competitor2PersonId());
                if (a1 == null || a2 == null) continue;
                a1.completedMatches++;
                a2.completedMatches++;
                a1.pointsFor += r.score1();
                a1.pointsAgainst += r.score2();
                a2.pointsFor += r.score2();
                a2.pointsAgainst += r.score1();
                if (r.draw() || r.winnerPersonId() == null) {
                    a1.draws++;
                    a2.draws++;
                    a1.matchPoints += opts.drawPoints();
                    a2.matchPoints += opts.drawPoints();
                } else if (Objects.equals(r.winnerPersonId(), r.competitor1PersonId())) {
                    a1.wins++;
                    a2.losses++;
                    a1.matchPoints += opts.winPoints();
                    a2.matchPoints += opts.lossPoints();
                } else {
                    a2.wins++;
                    a1.losses++;
                    a2.matchPoints += opts.winPoints();
                    a1.matchPoints += opts.lossPoints();
                }
            }
        }

        List<Acc> list = new ArrayList<>(accMap.values());
        Comparator<Acc> cmp = (a, b) -> {
            int mp = Double.compare(b.matchPoints, a.matchPoints);
            if (mp != 0) return mp;
            for (String tb : tieBreakers) {
                if ("HEAD_TO_HEAD".equalsIgnoreCase(tb)) {
                    int h2h = headToHeadCompare(a.comp.personId(), b.comp.personId(), completedResults);
                    if (h2h != 0) return h2h;
                } else if ("SCORE_DIFFERENTIAL".equalsIgnoreCase(tb) || "POINT_DIFFERENTIAL".equalsIgnoreCase(tb)) {
                    int d = Double.compare(b.diff(), a.diff());
                    if (d != 0) return d;
                } else if ("POINTS_SCORED".equalsIgnoreCase(tb) || "TOTAL_POINTS".equalsIgnoreCase(tb)) {
                    int pf = Double.compare(b.pointsFor, a.pointsFor);
                    if (pf != 0) return pf;
                } else if ("FEWEST_POINTS_ALLOWED".equalsIgnoreCase(tb)) {
                    int pa = Double.compare(a.pointsAgainst, b.pointsAgainst);
                    if (pa != 0) return pa;
                }
            }
            return 0;
        };

        list.sort(cmp.thenComparingInt(a -> a.comp.seed()));

        double leaderPts = list.isEmpty() ? 0.0 : list.get(0).matchPoints;
        List<StandingRow> rows = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            Acc cur = list.get(i);
            boolean tiedWithPrev = i > 0 && cmp.compare(list.get(i - 1), cur) == 0;
            boolean tiedWithNext = i + 1 < list.size() && cmp.compare(cur, list.get(i + 1)) == 0;
            int rank = tiedWithPrev ? rows.get(i - 1).rank() : (i + 1);
            rows.add(new StandingRow(
                rank,
                tiedWithPrev || tiedWithNext,
                cur.comp.personId(),
                cur.comp.fullName(),
                cur.comp.publicDisplayName(),
                cur.comp.clubOrTeam(),
                cur.comp.seed(),
                cur.completedMatches > 0 ? "COMPLETED" : "PENDING",
                cur.completedMatches,
                Math.max(1, competitors.size() - 1),
                cur.matchPoints,
                null,
                0,
                cur.matchPoints - leaderPts,
                null,
                cur.wins,
                cur.draws,
                cur.losses,
                cur.matchPoints,
                cur.pointsFor,
                cur.pointsAgainst,
                cur.diff(),
                cur.completedMatches > 0 ? "FINISHED" : "PENDING",
                0, 0, 0.0, 0, false
            ));
        }
        return rows;
    }

    /**
     * Computes live standings for ATTEMPT_RATIO (e.g., Board Breaking / Attempt & Success):
     * 1. completedCount DESC (e.g., 6/8 beats 5/5)
     * 2. exact ratio (completedCount / (double) declaredCount) DESC (e.g., 5/5 beats 5/6)
     * 3. tieBreakVotes DESC (judge vote breaks remaining ties)
     * Marks needsJudgeVote=true whenever 2+ finalized competitors share identical (completedCount, ratio, tieBreakVotes).
     */
    public static List<StandingRow> calculateAttemptRatioStandings(
        List<CompetitorRef> competitors,
        List<AttemptRecord> attempts,
        GroupOptions options
    ) {
        GroupOptions opts = options != null ? options : GroupOptions.defaults(GroupSubMode.INDIVIDUAL_HEAT, RankOrder.DESC);
        Map<UUID, List<AttemptRecord>> byPerson = new HashMap<>();
        if (attempts != null) {
            for (AttemptRecord ar : attempts) {
                byPerson.computeIfAbsent(ar.personId(), k -> new ArrayList<>()).add(ar);
            }
        }

        record RatioMetric(
            CompetitorRef comp,
            boolean validFinisher,
            String finishStatus,
            String queueStatus,
            int attemptsCompleted,
            int declaredCount,
            int completedCount,
            double exactRatio,
            double displayPct,
            int tieBreakVotes,
            int totalPenalties
        ) {}

        List<RatioMetric> metrics = new ArrayList<>(competitors.size());
        for (CompetitorRef c : competitors) {
            List<AttemptRecord> personAttempts = byPerson.getOrDefault(c.personId(), List.of());
            List<AttemptRecord> completed = personAttempts.stream()
                .filter(a -> "COMPLETED".equalsIgnoreCase(a.status()))
                .toList();
            int totalPenalties = personAttempts.stream().mapToInt(AttemptRecord::penaltyCount).sum();
            String queueStatus = deriveQueueStatus(personAttempts, opts.maxAttempts());
            int latestVotes = personAttempts.stream()
                .map(AttemptRecord::tieBreakVotes)
                .filter(Objects::nonNull)
                .reduce((first, second) -> second)
                .orElse(0);

            if (completed.isEmpty()) {
                // Still project live declared/completed counts for UP_NOW/PENDING rows
                AttemptRecord latest = personAttempts.isEmpty() ? null : personAttempts.get(personAttempts.size() - 1);
                int liveDecl = latest != null && latest.declaredCount() != null ? Math.max(0, latest.declaredCount()) : 0;
                int liveComp = latest != null && latest.completedCount() != null ? Math.max(0, latest.completedCount()) : 0;
                double liveExact = liveDecl > 0 ? Math.min(1.0, liveComp / (double) liveDecl) : 0.0;
                double livePct = round1Pct(liveExact * 100.0);
                String nonFinish = deriveNonFinishStatus(personAttempts);
                metrics.add(new RatioMetric(c, false, nonFinish, queueStatus, 0, liveDecl, liveComp, liveExact, livePct, latestVotes, totalPenalties));
                continue;
            }

            // Pick best completed attempt by (completedCount DESC, exactRatio DESC)
            AttemptRecord best = completed.stream()
                .max((a, b) -> {
                    int ca = a.completedCount() != null ? a.completedCount() : 0;
                    int cb = b.completedCount() != null ? b.completedCount() : 0;
                    int cc = Integer.compare(ca, cb);
                    if (cc != 0) return cc;
                    int da = a.declaredCount() != null ? a.declaredCount() : 0;
                    int db = b.declaredCount() != null ? b.declaredCount() : 0;
                    double ra = da > 0 ? Math.min(1.0, ca / (double) da) : 0.0;
                    double rb = db > 0 ? Math.min(1.0, cb / (double) db) : 0.0;
                    return Double.compare(ra, rb);
                })
                .orElse(completed.get(0));

            int decl = best.declaredCount() != null ? Math.max(0, best.declaredCount()) : 0;
            int rawComp = best.completedCount() != null ? Math.max(0, best.completedCount()) : 0;
            int comp = decl > 0 ? Math.min(rawComp, decl) : rawComp;
            double exactRatio = (decl > 0 && comp > 0) ? (comp / (double) decl) : 0.0;
            double displayPct = round1Pct(exactRatio * 100.0);
            metrics.add(new RatioMetric(c, true, "FINISHED", queueStatus, completed.size(), decl, comp, exactRatio, displayPct, latestVotes, totalPenalties));
        }

        Comparator<RatioMetric> cmp = (a, b) -> {
            if (a.validFinisher() != b.validFinisher()) {
                return a.validFinisher() ? -1 : 1;
            }
            if (!a.validFinisher()) {
                int sCmp = Integer.compare(nonFinishOrder(a.finishStatus()), nonFinishOrder(b.finishStatus()));
                return sCmp != 0 ? sCmp : Integer.compare(a.comp().seed(), b.comp().seed());
            }
            int cCmp = Integer.compare(b.completedCount(), a.completedCount());
            if (cCmp != 0) return cCmp;
            int rCmp = Double.compare(b.exactRatio(), a.exactRatio());
            if (rCmp != 0) return rCmp;
            return Integer.compare(b.tieBreakVotes(), a.tieBreakVotes());
        };

        metrics.sort(cmp.thenComparingInt(m -> m.comp().seed()));

        Integer leaderCompleted = (!metrics.isEmpty() && metrics.get(0).validFinisher()) ? metrics.get(0).completedCount() : null;

        List<StandingRow> rows = new ArrayList<>(metrics.size());
        for (int i = 0; i < metrics.size(); i++) {
            RatioMetric cur = metrics.get(i);
            boolean tiedWithPrev = i > 0 && cur.validFinisher() && metrics.get(i - 1).validFinisher()
                && cmp.compare(metrics.get(i - 1), cur) == 0;
            boolean tiedWithNext = i + 1 < metrics.size() && cur.validFinisher() && metrics.get(i + 1).validFinisher()
                && cmp.compare(cur, metrics.get(i + 1)) == 0;
            boolean isTied = tiedWithPrev || tiedWithNext;
            int rank = tiedWithPrev ? rows.get(i - 1).rank() : (i + 1);
            Double deltaScore = (cur.validFinisher() && leaderCompleted != null)
                ? (double) (cur.completedCount() - leaderCompleted)
                : null;

            rows.add(new StandingRow(
                rank,
                isTied,
                cur.comp().personId(),
                cur.comp().fullName(),
                cur.comp().publicDisplayName(),
                cur.comp().clubOrTeam(),
                cur.comp().seed(),
                cur.queueStatus(),
                cur.attemptsCompleted(),
                Math.max(1, opts.maxAttempts()),
                cur.validFinisher() ? (double) cur.completedCount() : null,
                null,
                cur.totalPenalties(),
                deltaScore,
                null,
                0, 0, 0, 0.0, 0.0, 0.0, 0.0,
                cur.finishStatus(),
                cur.declaredCount(),
                cur.completedCount(),
                cur.displayPct(),
                cur.tieBreakVotes(),
                cur.validFinisher() && isTied
            ));
        }
        return rows;
    }

    private static double round1Pct(double val) {
        return BigDecimal.valueOf(val).setScale(1, RoundingMode.HALF_UP).doubleValue();
    }

    /**
     * Selects top K eligible competitors from Group standings for Group-to-Bracket advancement.
     */
    public static List<CompetitorRef> selectTopKForBracket(List<StandingRow> standings, int advanceTopK) {
        if (standings == null || standings.isEmpty() || advanceTopK <= 0) {
            return List.of();
        }
        List<CompetitorRef> qualifiers = new ArrayList<>();
        int seed = 1;
        for (StandingRow row : standings) {
            if (qualifiers.size() >= advanceTopK) break;
            if ("DQ".equalsIgnoreCase(row.finishStatus()) || "DNS".equalsIgnoreCase(row.finishStatus())) {
                continue;
            }
            qualifiers.add(new CompetitorRef(
                row.personId(),
                row.fullName(),
                row.publicDisplayName(),
                row.clubOrTeam(),
                seed++
            ));
        }
        return qualifiers;
    }

    private static int headToHeadCompare(UUID aId, UUID bId, List<RoundRobinMatchResult> results) {
        int aWins = 0;
        int bWins = 0;
        for (RoundRobinMatchResult r : results) {
            boolean matches =
                (Objects.equals(r.competitor1PersonId(), aId) && Objects.equals(r.competitor2PersonId(), bId))
                || (Objects.equals(r.competitor1PersonId(), bId) && Objects.equals(r.competitor2PersonId(), aId));
            if (matches && !r.draw() && r.winnerPersonId() != null) {
                if (Objects.equals(r.winnerPersonId(), aId)) aWins++;
                else if (Objects.equals(r.winnerPersonId(), bId)) bWins++;
            }
        }
        return Integer.compare(bWins, aWins);
    }

    private static String deriveQueueStatus(List<AttemptRecord> attempts, int maxAttempts) {
        if (attempts == null || attempts.isEmpty()) return "IN_THE_HOLE";
        for (AttemptRecord a : attempts) {
            if ("UP_NOW".equalsIgnoreCase(a.status()) || "LIVE".equalsIgnoreCase(a.status())) return "UP_NOW";
        }
        for (AttemptRecord a : attempts) {
            if ("ON_DECK".equalsIgnoreCase(a.status()) || "STAGED".equalsIgnoreCase(a.status())) return "ON_DECK";
        }
        for (AttemptRecord a : attempts) {
            if ("HOLDING".equalsIgnoreCase(a.status())) return "HOLDING";
        }
        long done = attempts.stream()
            .filter(a -> "COMPLETED".equalsIgnoreCase(a.status()) || "DNF".equalsIgnoreCase(a.status())
                || "DNS".equalsIgnoreCase(a.status()) || "DQ".equalsIgnoreCase(a.status()))
            .count();
        if (done >= Math.max(1, maxAttempts)) return "COMPLETED";
        return "IN_THE_HOLE";
    }

    private static String deriveNonFinishStatus(List<AttemptRecord> attempts) {
        if (attempts == null || attempts.isEmpty()) return "PENDING";
        boolean hasDnf = attempts.stream().anyMatch(a -> "DNF".equalsIgnoreCase(a.status()));
        if (hasDnf) return "DNF";
        boolean hasDns = attempts.stream().anyMatch(a -> "DNS".equalsIgnoreCase(a.status()));
        if (hasDns) return "DNS";
        boolean hasDq = attempts.stream().anyMatch(a -> "DQ".equalsIgnoreCase(a.status()));
        if (hasDq) return "DQ";
        return "PENDING";
    }

    private static int nonFinishOrder(String status) {
        if ("DNF".equalsIgnoreCase(status)) return 1;
        if ("DNS".equalsIgnoreCase(status)) return 2;
        if ("DQ".equalsIgnoreCase(status)) return 3;
        return 4;
    }
}
