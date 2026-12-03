package com.kahua.tournament.model;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = EventRules.SparringRules.class, name = "SPARRING"),
    @JsonSubTypes.Type(value = EventRules.PanelJudgedRules.class, name = "PANEL_JUDGED"),
    @JsonSubTypes.Type(value = EventRules.BracketRules.class, name = "BRACKET"),
    @JsonSubTypes.Type(value = EventRules.TimedHeatRules.class, name = "TIMED_HEAT")
})
public sealed interface EventRules permits
    EventRules.SparringRules,
    EventRules.PanelJudgedRules,
    EventRules.BracketRules,
    EventRules.TimedHeatRules {

    record SparringRules(
        int rounds,
        int roundDurationSec,
        int restDurationSec,
        int overtimeSec,
        int maxWarnings,
        int pointGapCap,
        boolean suddenDeathOvertime
    ) implements EventRules {}

    record PanelJudgedRules(
        int judgeCount,
        String judgeInputMode, // TABLE_OPERATOR | JUDGE_DEVICES
        boolean dropHighLow,
        double minScore,
        double maxScore,
        double stepSize,
        String tieBreakPolicy // AUTOMATIC_ADD_DROPPED | RUN_OFF
    ) implements EventRules {}

    record BracketRules(
        int bestOf,
        boolean thirdPlaceMatch,
        boolean doubleElimination,
        int matchDurationSec
    ) implements EventRules {}

    record TimedHeatRules(
        int lanes,
        int maxAttempts,
        int timeLimitSec,
        String rankOrder // ASC | DESC
    ) implements EventRules {}
}
