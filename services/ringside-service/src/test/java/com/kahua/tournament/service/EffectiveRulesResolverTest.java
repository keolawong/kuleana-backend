package com.kahua.tournament.service;

import com.kahua.tournament.entity.Division;
import com.kahua.tournament.entity.DivisionRun;
import com.kahua.tournament.entity.EventConfig;
import com.kahua.tournament.model.EventRules;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EffectiveRulesResolverTest {

    private ObjectMapper objectMapper;
    private EffectiveRulesResolver resolver;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        resolver = new EffectiveRulesResolver(objectMapper);
    }

    @Test
    void normalizesLegacyV1SparringAndTimedHeatAndPanelJudgedToV2() {
        // Legacy SPARRING v1
        JsonNode v1Sparring = objectMapper.valueToTree(Map.of(
            "type", "SPARRING",
            "rounds", 3,
            "roundDurationSec", 90,
            "restDurationSec", 20,
            "pointGapCap", 10,
            "maxWarnings", 4,
            "suddenDeathOvertime", true,
            "overtimeSec", 60
        ));
        EventRules sparring = resolver.toEventRules(resolver.normalizeToV2Json(v1Sparring, "SINGLE_ELIMINATION", "SPARRING_MATCH", null));
        assertThat(sparring.schemaVersion()).isEqualTo(2);
        assertThat(sparring.scoringMode()).isEqualTo("POINTS");
        assertThat(sparring.clockConfig().rounds()).isEqualTo(3);
        assertThat(sparring.clockConfig().roundDurationSec()).isEqualTo(90);
        assertThat(sparring.clockConfig().overtimeMode()).isEqualTo("SUDDEN_DEATH");
        assertThat(sparring.scoringRules().pointGapRule().gapPoints()).isEqualTo(10.0);
        assertThat(sparring.scoringRules().dqRules().maxTotalPenaltiesBeforeDq()).isEqualTo(4);

        // Legacy TIMED_HEAT v1
        JsonNode v1Timed = objectMapper.valueToTree(Map.of(
            "type", "TIMED_HEAT",
            "maxAttempts", 2,
            "timeLimitSec", 45,
            "rankOrder", "ASC"
        ));
        EventRules timed = resolver.toEventRules(resolver.normalizeToV2Json(v1Timed, "TIMED_HEAT", "HEAT_TIMED", null));
        assertThat(timed.schemaVersion()).isEqualTo(2);
        assertThat(timed.scoringMode()).isEqualTo("TIME_ONLY");
        assertThat(timed.competitionFormat()).isEqualTo("GROUP");
        assertThat(timed.matchupCadence()).isEqualTo("ONE_AT_A_TIME");
        assertThat(timed.clockConfig().direction()).isEqualTo("COUNTUP");
        assertThat(timed.clockConfig().maxTimeLimitSec()).isEqualTo(45);
        assertThat(timed.groupConfig().maxAttempts()).isEqualTo(2);
        assertThat(timed.groupConfig().rankOrder()).isEqualTo("ASC");

        // Legacy PANEL_JUDGED v1
        JsonNode v1Judged = objectMapper.valueToTree(Map.of(
            "type", "PANEL_JUDGED",
            "judgeCount", 3,
            "dropHighLow", false,
            "minScore", 5.0,
            "maxScore", 9.9
        ));
        EventRules judged = resolver.toEventRules(resolver.normalizeToV2Json(v1Judged, "SCORED", "FORMS_SCOREBOARD", null));
        assertThat(judged.schemaVersion()).isEqualTo(2);
        assertThat(judged.scoringMode()).isEqualTo("PANEL_JUDGED");
        assertThat(judged.judgingConfig().judgeCount()).isEqualTo(3);
        assertThat(judged.judgingConfig().dropHighLow()).isFalse();
        assertThat(judged.judgingConfig().minScore()).isEqualTo(5.0);
        assertThat(judged.judgingConfig().maxScore()).isEqualTo(9.9);

        // Null / empty rules normalize cleanly to v2 defaults
        EventRules fromNull = resolver.toEventRules(resolver.normalizeToV2Json(null, null, null, null));
        assertThat(fromNull.schemaVersion()).isEqualTo(2);
        assertThat(fromNull.clockConfig().roundDurationSec()).isEqualTo(120);
        assertThat(fromNull.pointActions()).hasSize(3);
    }

    @Test
    void deepMergeInheritanceAppliesEventToDivisionToDivisionRunAndRespectsLock() {
        EventConfig eventConfig = EventConfig.builder()
            .scoringEngineType("SINGLE_ELIMINATION")
            .scoreboardTemplate("ADAPTIVE_V2")
            .rulesJson(objectMapper.valueToTree(Map.of(
                "schemaVersion", 2,
                "scoringMode", "POINTS",
                "clockConfig", Map.of(
                    "roundDurationSec", 180,
                    "restDurationSec", 45,
                    "rounds", 3
                ),
                "scoringRules", Map.of(
                    "pointGapRule", Map.of("enabled", true, "gapPoints", 12, "minFullRounds", 1)
                )
            )))
            .build();

        Division youthDiv = Division.builder()
            .ruleOverridesJson(objectMapper.valueToTree(Map.of(
                "clockConfig", Map.of("roundDurationSec", 90),
                "scoringRules", Map.of("pointGapRule", Map.of("gapPoints", 10))
            )))
            .build();

        DivisionRun divRun = DivisionRun.builder()
            .ruleOverridesJson(objectMapper.valueToTree(Map.of(
                "clockConfig", Map.of("rounds", 2)
            )))
            .build();

        EventRules resolved = resolver.resolveForDivisionRun(eventConfig, youthDiv, divRun);
        assertThat(resolved.clockConfig().roundDurationSec()).isEqualTo(90);
        assertThat(resolved.clockConfig().restDurationSec()).isEqualTo(45); // inherited from EventConfig
        assertThat(resolved.clockConfig().rounds()).isEqualTo(2);           // overridden by DivisionRun
        assertThat(resolved.scoringRules().pointGapRule().gapPoints()).isEqualTo(10.0);
        assertThat(resolved.scoringRules().pointGapRule().minFullRounds()).isEqualTo(1); // inherited

        // Lock rules and mutate parent EventConfig -> locked rules must NOT change
        JsonNode lockedSnapshot = resolver.computeUnlockedEffectiveJson(eventConfig, youthDiv, divRun);
        divRun.setLockedRulesJson(lockedSnapshot);
        divRun.setRulesLockedAtUtc(Instant.now());

        eventConfig.setRulesJson(objectMapper.valueToTree(Map.of(
            "schemaVersion", 2,
            "clockConfig", Map.of("roundDurationSec", 300, "restDurationSec", 99)
        )));

        EventRules afterParentEdit = resolver.resolveForDivisionRun(eventConfig, youthDiv, divRun);
        assertThat(afterParentEdit.clockConfig().roundDurationSec()).isEqualTo(90);
        assertThat(afterParentEdit.clockConfig().restDurationSec()).isEqualTo(45);
    }

    @Test
    void buildInitialClockStateJsonConsumesConfiguredRulesAndIndependentLanes() {
        JsonNode rulesJson = objectMapper.valueToTree(Map.of(
            "schemaVersion", 2,
            "scoringMode", "TIME_ONLY",
            "matchupCadence", "HEAD_TO_HEAD",
            "clockConfig", Map.of(
                "direction", "COUNTUP",
                "timingMode", "SHARED_START_INDEPENDENT_STOP",
                "roundDurationSec", 75,
                "rounds", 1,
                "injuryTimeout", Map.of("enabled", true, "durationSec", 90)
            )
        ));
        EventRules rules = resolver.toEventRules(resolver.normalizeToV2Json(rulesJson, null, null, null));
        ObjectNode clock = resolver.buildInitialClockStateJson(rules);

        assertThat(clock.get("direction").asString()).isEqualTo("COUNTUP");
        assertThat(clock.get("timingMode").asString()).isEqualTo("SHARED_START_INDEPENDENT_STOP");
        assertThat(clock.get("remainingMs").asLong()).isEqualTo(0L);
        assertThat(clock.get("roundDurationMs").asLong()).isEqualTo(75000L);
        assertThat(clock.get("maxRounds").asInt()).isEqualTo(1);
        assertThat(clock.has("lanes")).isTrue();
        assertThat(clock.get("lanes").has("red")).isTrue();
        assertThat(clock.get("lanes").has("blue")).isTrue();
        assertThat(clock.get("injuryTimeout").get("durationMs").asLong()).isEqualTo(90000L);
    }
}
