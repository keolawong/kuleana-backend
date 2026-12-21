package com.kahua.tournament.service;

import com.kahua.tournament.entity.Division;
import com.kahua.tournament.entity.DivisionRun;
import com.kahua.tournament.entity.EventConfig;
import com.kahua.tournament.model.EventRules;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Locale;

/**
 * Resolves hierarchical Ringside Board Configuration v2 rules:
 * Effective Rules = deepMerge(normalized(EventConfig.rulesJson), Division.ruleOverridesJson, DivisionRun.ruleOverridesJson).
 * Also transparently auto-normalizes schemaVersion 1 (or null/legacy) JSON into schemaVersion 2.
 */
@Service
@RequiredArgsConstructor
public class EffectiveRulesResolver {

    private final ObjectMapper objectMapper;

    /**
     * Resolves the effective rules for a DivisionRun.
     * If rules are already locked on the DivisionRun (lockedRulesJson != null), returns the normalized locked rules.
     * Otherwise deep-merges EventConfig -> Division -> DivisionRun overrides.
     */
    public EventRules resolveForDivisionRun(EventConfig eventConfig, Division division, DivisionRun divisionRun) {
        JsonNode json = resolveJsonForDivisionRun(eventConfig, division, divisionRun);
        return toEventRules(json);
    }

    /**
     * Resolves effective rules as a canonical schemaVersion 2 JsonNode for a DivisionRun.
     * Uses lockedRulesJson if present; otherwise merges EventConfig -> Division -> DivisionRun.
     */
    public JsonNode resolveJsonForDivisionRun(EventConfig eventConfig, Division division, DivisionRun divisionRun) {
        if (divisionRun != null && divisionRun.getLockedRulesJson() != null && !divisionRun.getLockedRulesJson().isNull()) {
            return normalizeToV2Json(
                divisionRun.getLockedRulesJson(),
                eventConfig != null ? eventConfig.getScoringEngineType() : null,
                eventConfig != null ? eventConfig.getScoreboardTemplate() : null,
                divisionRun.getBracketType()
            );
        }
        return computeUnlockedEffectiveJson(eventConfig, division, divisionRun);
    }

    /**
     * Computes unlocked effective rules by deep-merging EventConfig -> Division -> DivisionRun,
     * ignoring any existing lockedRulesJson (used during start-division rule locking and admin unlock preview).
     */
    public JsonNode computeUnlockedEffectiveJson(EventConfig eventConfig, Division division, DivisionRun divisionRun) {
        JsonNode baseV2 = normalizeToV2Json(
            eventConfig != null ? eventConfig.getRulesJson() : null,
            eventConfig != null ? eventConfig.getScoringEngineType() : null,
            eventConfig != null ? eventConfig.getScoreboardTemplate() : null,
            divisionRun != null ? divisionRun.getBracketType() : null
        );
        JsonNode merged = baseV2;
        if (division != null && division.getRuleOverridesJson() != null && division.getRuleOverridesJson().isObject()) {
            merged = deepMerge(merged, division.getRuleOverridesJson());
        }
        if (divisionRun != null && divisionRun.getRuleOverridesJson() != null && divisionRun.getRuleOverridesJson().isObject()) {
            merged = deepMerge(merged, divisionRun.getRuleOverridesJson());
        }
        if (merged instanceof ObjectNode obj) {
            obj.put("schemaVersion", EventRules.CURRENT_SCHEMA_VERSION);
        }
        return merged;
    }

    /**
     * Computes effective rules for an EventConfig + Division (without a DivisionRun).
     */
    public JsonNode resolveJsonForDivision(EventConfig eventConfig, Division division) {
        return computeUnlockedEffectiveJson(eventConfig, division, null);
    }

    /**
     * Normalizes any EventConfig/DivisionRun rules JSON (v1, legacy, null, or partial v2)
     * into a complete canonical schemaVersion 2 JsonNode.
     */
    public JsonNode normalizeToV2Json(JsonNode raw, String scoringEngineType, String scoreboardTemplate, String fallbackBracketType) {
        ObjectNode defaultsNode = (ObjectNode) objectMapper.valueToTree(EventRules.defaults());

        if (raw == null || raw.isNull() || !raw.isObject() || raw.isEmpty()) {
            applyLegacyHints(defaultsNode, scoringEngineType, scoreboardTemplate, fallbackBracketType);
            return defaultsNode;
        }

        int schemaVersion = raw.path("schemaVersion").asInt(0);
        if (schemaVersion >= EventRules.CURRENT_SCHEMA_VERSION) {
            ObjectNode merged = (ObjectNode) deepMerge(defaultsNode, raw);
            merged.put("schemaVersion", EventRules.CURRENT_SCHEMA_VERSION);
            return merged;
        }

        // Legacy / schemaVersion 1 auto-normalization
        ObjectNode v2 = defaultsNode.deepCopy();
        applyLegacyHints(v2, scoringEngineType, scoreboardTemplate, fallbackBracketType);

        String legacyType = raw.path("type").asString("").trim().toUpperCase(Locale.ROOT);
        ObjectNode clockConfig = (ObjectNode) v2.get("clockConfig");
        ObjectNode bracketConfig = (ObjectNode) v2.get("bracketConfig");
        ObjectNode groupConfig = (ObjectNode) v2.get("groupConfig");
        ObjectNode judgingConfig = (ObjectNode) v2.get("judgingConfig");
        ObjectNode scoringRules = (ObjectNode) v2.get("scoringRules");
        ObjectNode pointGapRule = (ObjectNode) scoringRules.get("pointGapRule");
        ObjectNode dqRules = (ObjectNode) scoringRules.get("dqRules");

        switch (legacyType) {
            case "PANEL_JUDGED" -> {
                v2.put("scoringMode", "PANEL_JUDGED");
                v2.put("competitionFormat", "GROUP");
                v2.put("matchupCadence", "ONE_AT_A_TIME");
                clockConfig.put("direction", "NONE");
                groupConfig.put("groupSubMode", "INDIVIDUAL_HEAT");
                groupConfig.put("rankOrder", "DESC");
                if (raw.hasNonNull("judgeCount")) judgingConfig.put("judgeCount", raw.get("judgeCount").asInt(5));
                if (raw.hasNonNull("dropHighLow")) judgingConfig.put("dropHighLow", raw.get("dropHighLow").asBoolean(true));
                if (raw.hasNonNull("minScore")) judgingConfig.put("minScore", raw.get("minScore").asDouble(0.0));
                if (raw.hasNonNull("maxScore")) judgingConfig.put("maxScore", raw.get("maxScore").asDouble(10.0));
                if (raw.hasNonNull("stepSize")) judgingConfig.put("scoreStep", raw.get("stepSize").asDouble(0.1));
            }
            case "TIMED_HEAT" -> {
                v2.put("scoringMode", "TIME_ONLY");
                v2.put("competitionFormat", "GROUP");
                v2.put("matchupCadence", "ONE_AT_A_TIME");
                clockConfig.put("direction", "COUNTUP");
                clockConfig.put("timingMode", "SHARED_CLOCK");
                ((ObjectNode) clockConfig.get("injuryTimeout")).put("enabled", false);
                groupConfig.put("groupSubMode", "INDIVIDUAL_HEAT");
                groupConfig.put("rankOrder", raw.path("rankOrder").asString("ASC"));
                if (raw.hasNonNull("maxAttempts")) groupConfig.put("maxAttempts", raw.get("maxAttempts").asInt(1));
                if (raw.hasNonNull("timeLimitSec") && raw.get("timeLimitSec").asInt(0) > 0) {
                    clockConfig.put("maxTimeLimitSec", raw.get("timeLimitSec").asInt());
                }
            }
            case "BRACKET" -> {
                v2.put("scoringMode", "POINTS");
                v2.put("competitionFormat", "BRACKET");
                v2.put("matchupCadence", "HEAD_TO_HEAD");
                if (raw.hasNonNull("bestOf")) {
                    int bestOf = raw.get("bestOf").asInt(3);
                    clockConfig.put("rounds", bestOf);
                    clockConfig.put("roundsToWin", (bestOf / 2) + 1);
                }
                if (raw.hasNonNull("thirdPlaceMatch")) {
                    bracketConfig.put("bronzePolicy", raw.get("thirdPlaceMatch").asBoolean(true) ? "SINGLE_BRONZE_PLAYOFF" : "DUAL_BRONZE");
                }
                if (raw.hasNonNull("doubleElimination") && raw.get("doubleElimination").asBoolean(false)) {
                    bracketConfig.put("bracketType", "DOUBLE_ELIMINATION");
                }
                if (raw.hasNonNull("matchDurationSec")) {
                    clockConfig.put("roundDurationSec", raw.get("matchDurationSec").asInt(120));
                }
            }
            case "SPARRING", "" -> {
                if (raw.hasNonNull("rounds")) {
                    int rounds = raw.get("rounds").asInt(2);
                    clockConfig.put("rounds", rounds);
                    clockConfig.put("roundsToWin", (rounds / 2) + 1);
                }
                if (raw.hasNonNull("roundDurationSec")) {
                    clockConfig.put("roundDurationSec", raw.get("roundDurationSec").asInt(120));
                }
                if (raw.hasNonNull("restDurationSec")) {
                    clockConfig.put("restDurationSec", raw.get("restDurationSec").asInt(30));
                }
                if (raw.hasNonNull("overtimeSec")) {
                    int otSec = raw.get("overtimeSec").asInt(0);
                    clockConfig.put("overtimeDurationSec", otSec);
                    if (raw.path("suddenDeathOvertime").asBoolean(false)) {
                        clockConfig.put("overtimeMode", "SUDDEN_DEATH");
                    } else if (otSec > 0) {
                        clockConfig.put("overtimeMode", "TIMED_OT");
                    }
                }
                if (raw.hasNonNull("pointGapCap")) {
                    int cap = raw.get("pointGapCap").asInt(12);
                    pointGapRule.put("enabled", cap > 0);
                    if (cap > 0) {
                        pointGapRule.put("gapPoints", cap);
                    }
                }
                if (raw.hasNonNull("maxWarnings")) {
                    int maxWarn = raw.get("maxWarnings").asInt(0);
                    if (maxWarn > 0) {
                        dqRules.put("maxTotalPenaltiesBeforeDq", maxWarn);
                    }
                }
            }
            default -> {
                // Unknown legacy type: preserve any overlapping v2 keys
            }
        }

        // Also overlay any v2-named fields that may already be present on a partial v1 payload
        for (String v2Key : List.of(
            "scoringMode", "competitionFormat", "bracketConfig", "groupConfig", "matchupCadence",
            "clockConfig", "judgingConfig", "scoringRules", "pointActions", "penaltyActions",
            "penaltyConversions", "hotkeyConfig", "audioConfig", "scoreboardConfig", "attemptRatioConfig"
        )) {
            if (raw.has(v2Key) && !raw.get(v2Key).isNull()) {
                JsonNode existing = v2.get(v2Key);
                JsonNode incoming = raw.get(v2Key);
                if (existing != null && existing.isObject() && incoming.isObject()) {
                    v2.set(v2Key, deepMerge(existing, incoming));
                } else {
                    v2.set(v2Key, incoming.deepCopy());
                }
            }
        }

        v2.put("schemaVersion", EventRules.CURRENT_SCHEMA_VERSION);
        return v2;
    }

    private void applyLegacyHints(ObjectNode v2, String scoringEngineType, String scoreboardTemplate, String fallbackBracketType) {
        String engine = scoringEngineType != null ? scoringEngineType.trim().toUpperCase(Locale.ROOT) : "";
        String template = scoreboardTemplate != null ? scoreboardTemplate.trim().toUpperCase(Locale.ROOT) : "";
        ObjectNode bracketConfig = (ObjectNode) v2.get("bracketConfig");
        ObjectNode clockConfig = (ObjectNode) v2.get("clockConfig");
        ObjectNode groupConfig = (ObjectNode) v2.get("groupConfig");

        if ("DOUBLE_ELIMINATION".equals(engine) || "DOUBLE_ELIMINATION".equalsIgnoreCase(fallbackBracketType)) {
            bracketConfig.put("bracketType", "DOUBLE_ELIMINATION");
        } else if ("BRAZILIAN_REPECHAGE".equals(engine) || "BRAZILIAN_REPECHAGE".equalsIgnoreCase(fallbackBracketType)) {
            bracketConfig.put("bracketType", "BRAZILIAN_REPECHAGE");
        } else if ("SCORED".equals(engine) || "FORMS_SCOREBOARD".equals(template) || "PANEL_JUDGED".equals(template)) {
            v2.put("scoringMode", "PANEL_JUDGED");
            v2.put("competitionFormat", "GROUP");
            v2.put("matchupCadence", "ONE_AT_A_TIME");
            clockConfig.put("direction", "NONE");
        } else if ("TIMED_HEAT".equals(engine) || "HEAT_TIMED".equals(template) || "TIME_ONLY".equals(template)) {
            v2.put("scoringMode", "TIME_ONLY");
            v2.put("competitionFormat", "GROUP");
            v2.put("matchupCadence", "ONE_AT_A_TIME");
            clockConfig.put("direction", "COUNTUP");
            groupConfig.put("rankOrder", "ASC");
        }
    }

    /**
     * Deep-merges overrideNode on top of baseNode.
     * Objects merge recursively; arrays and primitives replace wholesale.
     * Explicit null values in overrideNode clear optional nullable fields (or replace with null).
     */
    public JsonNode deepMerge(JsonNode baseNode, JsonNode overrideNode) {
        if (overrideNode == null || overrideNode.isNull()) {
            return baseNode != null ? baseNode.deepCopy() : objectMapper.createObjectNode();
        }
        if (baseNode == null || !baseNode.isObject() || !overrideNode.isObject()) {
            return overrideNode.deepCopy();
        }
        ObjectNode result = (ObjectNode) baseNode.deepCopy();
        for (var entry : overrideNode.properties()) {
            String key = entry.getKey();
            JsonNode overrideVal = entry.getValue();
            JsonNode baseVal = result.get(key);
            if (overrideVal != null && overrideVal.isObject() && baseVal != null && baseVal.isObject()) {
                result.set(key, deepMerge(baseVal, overrideVal));
            } else if (overrideVal == null || overrideVal.isNull()) {
                result.putNull(key);
            } else if (overrideVal instanceof ArrayNode) {
                result.set(key, overrideVal.deepCopy());
            } else {
                result.set(key, overrideVal.deepCopy());
            }
        }
        return result;
    }

    /**
     * Converts a normalized v2 JsonNode into a strongly-typed EventRules record.
     */
    public EventRules toEventRules(JsonNode normalizedV2Json) {
        if (normalizedV2Json == null || normalizedV2Json.isNull()) {
            return EventRules.defaults();
        }
        return objectMapper.treeToValue(normalizedV2Json, EventRules.class);
    }

    /**
     * Builds initial clock_state_json for a newly generated MatchOrHeat directly from EventRules
     * (zero hardcoded 120000ms or 2 rounds).
     */
    public ObjectNode buildInitialClockStateJson(EventRules rules) {
        EventRules r = rules != null ? rules : EventRules.defaults();
        EventRules.ClockConfig cc = r.clockConfig() != null ? r.clockConfig() : EventRules.ClockConfig.defaults();
        ObjectNode clock = objectMapper.createObjectNode();

        boolean isCountUp = "COUNTUP".equalsIgnoreCase(cc.direction()) || "TIME_ONLY".equalsIgnoreCase(r.scoringMode());
        long durationMs = Math.max(0L, cc.roundDurationSec() * 1000L);

        clock.put("running", false);
        clock.put("direction", cc.direction() != null ? cc.direction() : "COUNTDOWN");
        clock.put("timingMode", cc.timingMode() != null ? cc.timingMode() : "SHARED_CLOCK");
        clock.put("remainingMs", isCountUp ? 0L : durationMs);
        clock.put("elapsedMs", 0L);
        clock.put("roundDurationMs", durationMs);
        clock.put("restDurationMs", Math.max(0L, cc.restDurationSec() * 1000L));
        clock.put("round", 1);
        clock.put("maxRounds", Math.max(1, cc.rounds()));
        clock.put("roundScoringMode", cc.roundScoringMode() != null ? cc.roundScoringMode() : "CUMULATIVE");
        clock.put("roundsToWin", Math.max(1, cc.roundsToWin()));
        clock.put("phase", "REGULATION");
        clock.put("overtimeMode", cc.overtimeMode() != null ? cc.overtimeMode() : "NONE");
        if (cc.maxTimeLimitSec() != null) {
            clock.put("maxTimeLimitMs", cc.maxTimeLimitSec() * 1000L);
        }

        // Independent lane stopwatches for SHARED_START_INDEPENDENT_STOP
        if ("SHARED_START_INDEPENDENT_STOP".equalsIgnoreCase(cc.timingMode())) {
            ObjectNode lanes = objectMapper.createObjectNode();
            ObjectNode redLane = objectMapper.createObjectNode();
            redLane.put("running", false);
            redLane.put("elapsedMs", 0L);
            redLane.put("stopped", false);
            ObjectNode blueLane = objectMapper.createObjectNode();
            blueLane.put("running", false);
            blueLane.put("elapsedMs", 0L);
            blueLane.put("stopped", false);
            lanes.set("red", redLane);
            lanes.set("blue", blueLane);
            clock.set("lanes", lanes);
        }

        // Injury timeout state
        EventRules.InjuryTimeoutConfig it = cc.injuryTimeout() != null ? cc.injuryTimeout() : EventRules.InjuryTimeoutConfig.defaults();
        ObjectNode injuryNode = objectMapper.createObjectNode();
        injuryNode.put("active", false);
        injuryNode.put("enabled", it.enabled());
        injuryNode.put("durationMs", Math.max(0L, it.durationSec() * 1000L));
        injuryNode.put("remainingMs", Math.max(0L, it.durationSec() * 1000L));
        injuryNode.putNull("side");
        clock.set("injuryTimeout", injuryNode);

        return clock;
    }
}
