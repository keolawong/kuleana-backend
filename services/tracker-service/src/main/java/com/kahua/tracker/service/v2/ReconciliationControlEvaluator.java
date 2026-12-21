package com.kahua.tracker.service.v2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kahua.tracker.entity.v2.ControlDefinition;
import com.kahua.tracker.entity.v2.ProcessHop;
import com.kahua.tracker.entity.v2.ProcessInstance;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Deterministic evaluator for inter-hop and parent-child reconciliation controls.
 * All numeric comparisons use exact {@link BigDecimal} arithmetic (never floating-point).
 */
@Service
@RequiredArgsConstructor
public class ReconciliationControlEvaluator {

    public static final Set<String> SUPPORTED_RULE_TYPES = Set.of(
            "COUNT_MATCH",
            "BALANCE_MATCH",
            "BALANCE_EQUATION",
            "CHILD_COUNT_SUM_MATCH",
            "CHILD_BALANCE_SUM_MATCH"
    );

    private final ObjectMapper objectMapper;

    public record EvaluationResult(String outcome, ObjectNode evidence) {
        public boolean isPass() {
            return "PASS".equals(outcome);
        }

        public boolean isFail() {
            return "FAIL".equals(outcome);
        }

        public String message() {
            return evidence != null && evidence.has("message") ? evidence.get("message").asText() : "";
        }
    }

    /**
     * Evaluates a {@link ControlDefinition} against the current transition payload, hop history,
     * and direct child process snapshots.
     */
    public EvaluationResult evaluate(
            ControlDefinition control,
            ProcessInstance process,
            List<ProcessHop> hopHistory,
            JsonNode currentPayload,
            List<ProcessInstance> directChildren,
            List<JsonNode> childPayloads
    ) {
        JsonNode rule = control.getRuleJsonb();
        if (rule == null || !rule.hasNonNull("ruleType")) {
            return skip("NONE", null, null, "No ruleType specified on control definition " + control.getCode());
        }

        String ruleType = rule.get("ruleType").asText().trim().toUpperCase(Locale.ROOT);
        if (!SUPPORTED_RULE_TYPES.contains(ruleType)) {
            return skip(ruleType, null, null, "Unsupported ruleType: " + ruleType);
        }

        return switch (ruleType) {
            case "COUNT_MATCH" -> evaluateMatch(ruleType, rule, hopHistory, currentPayload, "count", BigDecimal.ZERO);
            case "BALANCE_MATCH" -> evaluateMatch(ruleType, rule, hopHistory, currentPayload, "balance", BigDecimal.ZERO);
            case "BALANCE_EQUATION" -> evaluateBalanceEquation(rule, hopHistory, currentPayload);
            case "CHILD_COUNT_SUM_MATCH" -> evaluateChildSumMatch(ruleType, rule, process, currentPayload, childPayloads, "count");
            case "CHILD_BALANCE_SUM_MATCH" -> evaluateChildSumMatch(ruleType, rule, process, currentPayload, childPayloads, "balance");
            default -> skip(ruleType, null, null, "Unhandled ruleType: " + ruleType);
        };
    }

    private EvaluationResult evaluateMatch(
            String ruleType,
            JsonNode rule,
            List<ProcessHop> hopHistory,
            JsonNode currentPayload,
            String defaultField,
            BigDecimal defaultTolerance
    ) {
        String field = textOrDefault(rule, "field", defaultField);
        String refField = textOrDefault(rule, "referenceField", field);
        String refSource = textOrDefault(rule, "referenceSource", "PREVIOUS_HOP").toUpperCase(Locale.ROOT);
        BigDecimal tolerance = decimalOrDefault(rule, "tolerance", defaultTolerance);

        JsonNode referencePayload = resolveReferencePayload(refSource, hopHistory);
        if (referencePayload == null) {
            return skip(ruleType, field, refSource, "Reference source " + refSource + " not found in hop history");
        }

        BigDecimal expected = readDecimal(referencePayload, refField);
        BigDecimal actual = readDecimal(currentPayload, field);
        if (expected == null || actual == null) {
            return fail(ruleType, field, refSource, expected, actual, null, tolerance,
                    "Missing numeric field for " + ruleType + " (expected field='" + refField + "', actual field='" + field + "')");
        }

        return compareWithTolerance(ruleType, field, refSource, expected, actual, tolerance);
    }

    private EvaluationResult evaluateBalanceEquation(
            JsonNode rule,
            List<ProcessHop> hopHistory,
            JsonNode currentPayload
    ) {
        String ruleType = "BALANCE_EQUATION";
        String baseField = textOrDefault(rule, "baseField", "balance");
        String deltaField = textOrDefault(rule, "deltaField", "delta");
        String targetField = textOrDefault(rule, "targetField", "balance");
        String refSource = textOrDefault(rule, "referenceSource", "PREVIOUS_HOP").toUpperCase(Locale.ROOT);
        BigDecimal tolerance = decimalOrDefault(rule, "tolerance", BigDecimal.ZERO);

        JsonNode referencePayload = resolveReferencePayload(refSource, hopHistory);
        if (referencePayload == null) {
            return skip(ruleType, targetField, refSource, "Reference source " + refSource + " not found in hop history");
        }

        BigDecimal base = readDecimal(referencePayload, baseField);
        BigDecimal delta = readDecimal(currentPayload, deltaField);
        BigDecimal actual = readDecimal(currentPayload, targetField);
        if (base == null || delta == null || actual == null) {
            return fail(ruleType, targetField, refSource, null, actual, null, tolerance,
                    "Missing numeric field(s) for BALANCE_EQUATION (base='" + baseField + "', delta='" + deltaField + "', target='" + targetField + "')");
        }

        BigDecimal expected = base.add(delta);
        return compareWithTolerance(ruleType, targetField, refSource, expected, actual, tolerance);
    }

    private EvaluationResult evaluateChildSumMatch(
            String ruleType,
            JsonNode rule,
            ProcessInstance process,
            JsonNode currentPayload,
            List<JsonNode> childPayloads,
            String defaultField
    ) {
        String field = textOrDefault(rule, "field", defaultField);
        String childField = textOrDefault(rule, "childField", field);
        BigDecimal tolerance = decimalOrDefault(rule, "tolerance", BigDecimal.ZERO);
        String refSource = "CHILDREN_SUM";

        BigDecimal expected = readDecimal(currentPayload, field);
        if (expected == null && process != null) {
            expected = readDecimal(process.getMetadataJsonb(), field);
        }
        if (expected == null) {
            return fail(ruleType, field, refSource, null, null, null, tolerance,
                    "Parent missing numeric field '" + field + "' for " + ruleType);
        }

        BigDecimal sum = BigDecimal.ZERO;
        if (childPayloads != null) {
            for (JsonNode childPayload : childPayloads) {
                BigDecimal val = readDecimal(childPayload, childField);
                if (val != null) {
                    sum = sum.add(val);
                }
            }
        }

        return compareWithTolerance(ruleType, field, refSource, expected, sum, tolerance);
    }

    private EvaluationResult compareWithTolerance(
            String ruleType,
            String field,
            String refSource,
            BigDecimal expected,
            BigDecimal actual,
            BigDecimal tolerance
    ) {
        BigDecimal variance = actual.subtract(expected);
        boolean withinTolerance = variance.abs().compareTo(tolerance) <= 0;
        String msg = withinTolerance
                ? String.format("%s passed: expected=%s, actual=%s, variance=%s (tolerance=%s)",
                    ruleType, expected.toPlainString(), actual.toPlainString(), variance.toPlainString(), tolerance.toPlainString())
                : String.format("%s failed: expected=%s, actual=%s, variance=%s exceeds tolerance=%s",
                    ruleType, expected.toPlainString(), actual.toPlainString(), variance.toPlainString(), tolerance.toPlainString());

        ObjectNode evidence = buildEvidence(ruleType, field, refSource, expected, actual, variance, tolerance, msg);
        return new EvaluationResult(withinTolerance ? "PASS" : "FAIL", evidence);
    }

    private JsonNode resolveReferencePayload(String refSource, List<ProcessHop> hopHistory) {
        if (hopHistory == null || hopHistory.isEmpty()) {
            return null;
        }
        if (refSource.startsWith("STEP_KEY:")) {
            String targetStepKey = refSource.substring("STEP_KEY:".length()).trim();
            for (int i = hopHistory.size() - 1; i >= 0; i--) {
                ProcessHop hop = hopHistory.get(i);
                if (targetStepKey.equalsIgnoreCase(hop.getStepKey()) && hop.getPayloadJsonb() != null) {
                    return hop.getPayloadJsonb();
                }
            }
            return null;
        }
        // PREVIOUS_HOP: find most recent hop with non-null payload
        for (int i = hopHistory.size() - 1; i >= 0; i--) {
            ProcessHop hop = hopHistory.get(i);
            if (hop.getPayloadJsonb() != null) {
                return hop.getPayloadJsonb();
            }
        }
        return null;
    }

    private EvaluationResult skip(String ruleType, String field, String refSource, String message) {
        return new EvaluationResult("SKIP", buildEvidence(ruleType, field, refSource, null, null, null, null, message));
    }

    private EvaluationResult fail(
            String ruleType, String field, String refSource,
            BigDecimal expected, BigDecimal actual, BigDecimal variance,
            BigDecimal tolerance, String message
    ) {
        return new EvaluationResult("FAIL", buildEvidence(ruleType, field, refSource, expected, actual, variance, tolerance, message));
    }

    private ObjectNode buildEvidence(
            String ruleType, String field, String refSource,
            BigDecimal expected, BigDecimal actual, BigDecimal variance,
            BigDecimal tolerance, String message
    ) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("ruleType", ruleType);
        if (field != null) node.put("field", field); else node.putNull("field");
        if (refSource != null) node.put("referenceSource", refSource); else node.putNull("referenceSource");
        if (expected != null) node.put("expected", expected.toPlainString()); else node.putNull("expected");
        if (actual != null) node.put("actual", actual.toPlainString()); else node.putNull("actual");
        if (variance != null) node.put("variance", variance.toPlainString()); else node.putNull("variance");
        if (tolerance != null) node.put("tolerance", tolerance.toPlainString()); else node.putNull("tolerance");
        node.put("message", message);
        return node;
    }

    private static BigDecimal readDecimal(JsonNode node, String field) {
        if (node == null || field == null || !node.hasNonNull(field)) {
            return null;
        }
        JsonNode val = node.get(field);
        if (val.isNumber()) {
            return val.decimalValue();
        }
        if (val.isTextual()) {
            try {
                return new BigDecimal(val.asText().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String textOrDefault(JsonNode node, String field, String fallback) {
        if (node != null && node.hasNonNull(field) && !node.get(field).asText().isBlank()) {
            return node.get(field).asText().trim();
        }
        return fallback;
    }

    private static BigDecimal decimalOrDefault(JsonNode node, String field, BigDecimal fallback) {
        BigDecimal parsed = readDecimal(node, field);
        return parsed != null ? parsed : fallback;
    }
}
