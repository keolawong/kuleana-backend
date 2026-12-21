package com.kahua.tournament.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * Ringside Board Configuration v2 contract (schemaVersion = 2).
 * Governs EventConfig.rules_json, Division.rule_overrides_json,
 * DivisionRun.rule_overrides_json, and DivisionRun.locked_rules_json.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EventRules(
    int schemaVersion,
    String scoringMode,
    String competitionFormat,
    BracketConfig bracketConfig,
    GroupConfig groupConfig,
    String matchupCadence,
    ClockConfig clockConfig,
    JudgingConfig judgingConfig,
    ScoringRules scoringRules,
    List<PointAction> pointActions,
    List<PenaltyAction> penaltyActions,
    List<PenaltyConversion> penaltyConversions,
    HotkeyConfig hotkeyConfig,
    AudioConfig audioConfig,
    ScoreboardConfig scoreboardConfig,
    AttemptRatioConfig attemptRatioConfig
) {

    public static final int CURRENT_SCHEMA_VERSION = 2;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AttemptRatioConfig(
        String itemLabel,
        boolean showPercentageOnBoard,
        boolean judgeVoteTieBreaker,
        boolean requirePreBreakDeclarations
    ) {
        public static AttemptRatioConfig defaults() {
            return new AttemptRatioConfig("Boards", true, true, true);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BracketConfig(
        String bracketType,
        String bronzePolicy,
        boolean grandFinalsReset,
        String repechageVariant,
        int repechageMinCompetitors,
        boolean skipTrueSecondIfAlreadyMet,
        boolean dqDropsToLosers
    ) {
        public static BracketConfig defaults() {
            return new BracketConfig(
                "SINGLE_ELIMINATION",
                "SINGLE_BRONZE_PLAYOFF",
                true,
                "TRUE_SECOND_BRAZILIAN",
                3,
                true,
                false
            );
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GroupConfig(
        String groupSubMode,
        String rankOrder,
        int maxAttempts,
        String attemptAggregation,
        List<String> tieBreakers,
        int advanceTopK
    ) {
        public static GroupConfig defaults() {
            return new GroupConfig(
                "INDIVIDUAL_HEAT",
                "DESC",
                1,
                "BEST_ATTEMPT",
                List.of("NEXT_BEST_ATTEMPT", "FEWEST_PENALTIES", "MANUAL_PLAYOFF"),
                0
            );
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InjuryTimeoutConfig(
        boolean enabled,
        int durationSec,
        Integer maxPerCompetitor,
        boolean pauseMatchClock,
        String autoActionOnExpiry
    ) {
        public static InjuryTimeoutConfig defaults() {
            return new InjuryTimeoutConfig(
                true,
                120,
                1,
                true,
                "MEDICAL_FORFEIT_PROMPT"
            );
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ClockConfig(
        String direction,
        String timingMode,
        boolean allowManualClockEdit,
        boolean allowManualTimeEntry,
        int rounds,
        String roundScoringMode,
        int roundsToWin,
        boolean resetPenaltiesEachRound,
        int roundDurationSec,
        int restDurationSec,
        boolean autoStartRest,
        Integer maxTimeLimitSec,
        int precisionDecimals,
        String overtimeMode,
        int overtimeDurationSec,
        InjuryTimeoutConfig injuryTimeout
    ) {
        public static ClockConfig defaults() {
            return new ClockConfig(
                "COUNTDOWN",
                "SHARED_CLOCK",
                true,
                true,
                3,
                "CUMULATIVE",
                2,
                true,
                120,
                30,
                false,
                null,
                2,
                "NONE",
                60,
                InjuryTimeoutConfig.defaults()
            );
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record JudgingConfig(
        int judgeCount,
        boolean dropHighLow,
        double minScore,
        double maxScore,
        double scoreStep,
        String decisionType
    ) {
        public static JudgingConfig defaults() {
            return new JudgingConfig(5, true, 0.0, 10.0, 0.1, "DECIMAL");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PointGapRule(
        boolean enabled,
        double gapPoints,
        String triggerTiming,
        int minFullRounds
    ) {
        public static PointGapRule defaults() {
            return new PointGapRule(true, 12.0, "AFTER_MIN_ROUND", 1);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DqRules(
        Integer maxTotalPenaltiesBeforeDq,
        Double maxPenaltyPointsBeforeDq,
        String fullPointPenaltyTarget
    ) {
        public static DqRules defaults() {
            return new DqRules(null, 5.0, "AWARD_TO_OPPONENT");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ScoringRules(
        String scoreInputMode,
        boolean allowNegativeScores,
        PointGapRule pointGapRule,
        Double maxScoreCap,
        DqRules dqRules
    ) {
        public static ScoringRules defaults() {
            return new ScoringRules(
                "BOTH",
                false,
                PointGapRule.defaults(),
                null,
                DqRules.defaults()
            );
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PointAction(
        String id,
        String label,
        double delta,
        String color,
        String hotkey,
        String appliesTo
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PenaltyAction(
        String id,
        String label,
        String effectType,
        double value,
        Long deltaMs,
        double penaltyWeight,
        Integer maxCountBeforeDq,
        String color,
        boolean requiresConfirmation
    ) {
        public long effectiveDeltaMs() {
            if (deltaMs != null) {
                return deltaMs;
            }
            return Math.round(value);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PenaltyConversion(
        String id,
        String sourcePenaltyId,
        int sourceCount,
        String targetPenaltyId,
        int targetCount
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record HotkeyConfig(
        String arrowUp,
        String arrowDown,
        String arrowLeftRightAction
    ) {
        public static HotkeyConfig defaults() {
            return new HotkeyConfig("START_PAUSE_CLOCK", "INJURY_TIMEOUT", "ADD_POINT_1");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AudioConfig(
        boolean roundEndHorn,
        boolean injuryExpiryBuzzer,
        boolean mutedByDefault
    ) {
        public static AudioConfig defaults() {
            return new AudioConfig(true, true, false);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ScoreboardConfig(
        boolean holdResultAfterFinish,
        boolean showLeaderboardOverlay,
        boolean showOnDeckQueue
    ) {
        public static ScoreboardConfig defaults() {
            return new ScoreboardConfig(true, true, true);
        }
    }

    public static EventRules defaults() {
        return new EventRules(
            CURRENT_SCHEMA_VERSION,
            "POINTS",
            "BRACKET",
            BracketConfig.defaults(),
            GroupConfig.defaults(),
            "HEAD_TO_HEAD",
            ClockConfig.defaults(),
            JudgingConfig.defaults(),
            ScoringRules.defaults(),
            List.of(
                new PointAction("pt_1", "Point 1", 1.0, "cyan-mid", "1", "SIDE_A_AND_B"),
                new PointAction("pt_2", "Point 2", 2.0, "green-mid", "2", "SIDE_A_AND_B"),
                new PointAction("pt_3", "Point 3", 3.0, "purple-mid", "3", "SIDE_A_AND_B")
            ),
            List.of(
                new PenaltyAction("pen_half", "Half-Point", "WARNING_ONLY", 0.5, null, 0.5, null, "amber-light", false),
                new PenaltyAction("pen_full", "Full-Point", "AWARD_OPPONENT_POINTS", 1.0, null, 1.0, 5, "amber-deep", false),
                new PenaltyAction("pen_yellow", "Yellow Card", "WARNING_ONLY", 0.0, null, 0.0, null, "amber-mid", false),
                new PenaltyAction("pen_red", "Red Card", "DISQUALIFY", 0.0, null, 0.0, 1, "red-deep", true)
            ),
            List.of(
                new PenaltyConversion("conv_half_to_full", "pen_half", 2, "pen_full", 1),
                new PenaltyConversion("conv_yellow_to_red", "pen_yellow", 2, "pen_red", 1)
            ),
            HotkeyConfig.defaults(),
            AudioConfig.defaults(),
            ScoreboardConfig.defaults(),
            AttemptRatioConfig.defaults()
        );
    }
}
