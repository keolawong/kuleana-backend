package com.kahua.tournament.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ScoreDtos {

    private ScoreDtos() {}

    public record ScoreEventCommand(
        @NotNull UUID idempotencyKey,
        UUID ringId,
        UUID matchId,
        @NotBlank String eventType,
        @NotNull JsonNode payload,
        String reasonCode,
        Long expectedStateVersion
    ) {}

    public record BatchScoreEventRequest(
        @NotEmpty @Valid List<ScoreEventCommand> events
    ) {}

    public record ScoreEventResult(
        UUID idempotencyKey,
        UUID eventId,
        long seqNo,
        boolean deduplicated,
        Long newStateVersion
    ) {}

    public record BatchScoreEventResponse(
        List<ScoreEventResult> results
    ) {}

    public record ConflictResponse(
        String message,
        UUID matchId,
        long currentStateVersion,
        JsonNode participantsJson,
        JsonNode clockStateJson
    ) {}

    // --- Strictly PII-Free Public Projections ---

    public record PublicCompetitorDto(
        UUID id,
        Integer competitorNumber,
        String publicDisplayName,
        String clubOrTeam,
        int seed,
        String status
    ) {}

    public record PublicMatchSummaryDto(
        UUID id,
        int roundNumber,
        int positionInRound,
        UUID nextMatchId,
        String status,
        JsonNode participantsJson,
        JsonNode clockStateJson
    ) {}

    public record PublicRingBoardDto(
        UUID tournamentId,
        String tournamentName,
        UUID ringId,
        String ringName,
        String ringStatus,
        UUID activeDivisionRunId,
        String divisionName,
        String scoreboardTemplate,
        JsonNode lockedRulesJson,
        PublicMatchSummaryDto activeMatch,
        List<PublicMatchSummaryDto> divisionMatches,
        List<PublicCompetitorDto> onDeck,
        List<PublicCompetitorDto> inTheHole,
        String broadcastBanner,
        JsonNode terminology,
        long latestSeqNo,
        boolean declarationsLocked,
        Instant declarationsLockedAtUtc
    ) {}

    public record PublicDivisionStandingsDto(
        UUID divisionRunId,
        String divisionName,
        String status,
        String scoreboardTemplate,
        UUID ringId,
        String ringName,
        List<PublicCompetitorDto> competitors,
        List<PublicMatchSummaryDto> finalizedMatches
    ) {}

    public record PublicTournamentOverviewDto(
        UUID tournamentId,
        String tournamentName,
        String status,
        Instant startsAtUtc,
        JsonNode terminology,
        List<PublicRingBoardDto> rings,
        List<PublicDivisionStandingsDto> divisions
    ) {}

    // --- Hierarchical Rules & Override DTOs (v2) ---

    public record EffectiveRulesResponse(
        UUID divisionId,
        UUID divisionRunId,
        UUID eventConfigId,
        boolean locked,
        Instant rulesLockedAtUtc,
        JsonNode ruleOverrides,
        JsonNode lockedRules,
        JsonNode effectiveRules
    ) {}

    public record BulkRuleOverrideRequest(
        @NotEmpty List<UUID> divisionIds,
        @NotNull JsonNode ruleOverrides,
        String mode // MERGE (default) | REPLACE
    ) {}

    public record EmergencyRuleOverrideRequest(
        @NotBlank String reasonCode,
        String note,
        JsonNode ruleOverrides,
        JsonNode lockedRules
    ) {}
}
