package com.kahua.tournament.controller;

import com.kahua.tournament.dto.ScoreDtos.*;
import com.kahua.tournament.entity.*;
import com.kahua.tournament.repository.*;
import com.kahua.tournament.service.BracketService;
import com.kahua.tournament.service.EffectiveRulesResolver;
import com.kahua.tournament.service.TournamentSseService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/public/tournaments")
@RequiredArgsConstructor
public class PublicTournamentController {

    private final TournamentRepository tournamentRepository;
    private final RingRepository ringRepository;
    private final DivisionRepository divisionRepository;
    private final DivisionRunRepository divisionRunRepository;
    private final EventConfigRepository eventConfigRepository;
    private final CompetitorEntryRepository competitorEntryRepository;
    private final MatchOrHeatRepository matchOrHeatRepository;
    private final ScoreEventRepository scoreEventRepository;
    private final BracketResultRepository bracketResultRepository;
    private final BracketService bracketService;
    private final EffectiveRulesResolver effectiveRulesResolver;
    private final TournamentSseService sseService;
    private final tools.jackson.databind.ObjectMapper objectMapper;

    public record PublicTournamentListItemDto(
        UUID tournamentId,
        String name,
        String status,
        java.time.Instant startsAtUtc,
        int ringCount,
        int divisionCount
    ) {}

    @GetMapping
    public ResponseEntity<List<PublicTournamentListItemDto>> listTournaments() {
        List<PublicTournamentListItemDto> items = tournamentRepository.findAll().stream()
            .sorted((a, b) -> b.getCreatedAtUtc().compareTo(a.getCreatedAtUtc()))
            .map(t -> new PublicTournamentListItemDto(
                t.getId(),
                t.getName(),
                t.getStatus(),
                t.getStartsAtUtc(),
                ringRepository.findByTournamentIdOrderByDisplayOrderAsc(t.getId()).size(),
                divisionRunRepository.findByTournamentIdOrderBySequenceOrderAsc(t.getId()).size()
            ))
            .toList();
        return ResponseEntity.ok(items);
    }

    @GetMapping("/{tournamentId}/overview")
    public ResponseEntity<PublicTournamentOverviewDto> getOverview(@PathVariable UUID tournamentId) {
        Tournament tournament = tournamentRepository.findById(tournamentId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));

        List<Ring> rings = ringRepository.findByTournamentIdOrderByDisplayOrderAsc(tournamentId);
        List<DivisionRun> divisions = divisionRunRepository.findByTournamentIdOrderBySequenceOrderAsc(tournamentId);
        Map<UUID, EventConfig> configs = eventConfigRepository.findByOrgIdOrderByNameAsc(tournament.getOrgId())
            .stream().collect(Collectors.toMap(EventConfig::getId, Function.identity()));
        Map<UUID, Ring> ringMap = rings.stream().collect(Collectors.toMap(Ring::getId, Function.identity()));
        long latestSeq = scoreEventRepository.findMaxSeqNoByTournamentId(tournamentId);

        List<PublicRingBoardDto> ringDtos = rings.stream()
            .map(r -> buildRingBoard(tournament, r, divisions, configs, latestSeq))
            .toList();

        List<PublicDivisionStandingsDto> divisionDtos = divisions.stream()
            .map(d -> {
                EventConfig cfg = configs.get(d.getEventConfigId());
                Ring ring = d.getRingId() != null ? ringMap.get(d.getRingId()) : null;
                List<PublicCompetitorDto> comps = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(d.getId())
                    .stream().map(this::toPublicCompetitor).toList();
                // Public Mobile Portal only exposes FINALIZED (COMPLETED) matches
                List<PublicMatchSummaryDto> finalized = matchOrHeatRepository
                    .findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(d.getId())
                    .stream()
                    .filter(m -> "COMPLETED".equals(m.getStatus()))
                    .map(this::toPublicMatch)
                    .toList();
                return new PublicDivisionStandingsDto(
                    d.getId(),
                    d.getName(),
                    d.getStatus(),
                    cfg != null ? cfg.getScoreboardTemplate() : "SPARRING_MATCH",
                    ring != null ? ring.getId() : null,
                    ring != null ? ring.getName() : null,
                    comps,
                    finalized
                );
            })
            .toList();

        return ResponseEntity.ok(new PublicTournamentOverviewDto(
            tournament.getId(),
            tournament.getName(),
            tournament.getStatus(),
            tournament.getStartsAtUtc(),
            tournament.getSettingsJson() != null ? tournament.getSettingsJson().get("terminology") : null,
            ringDtos,
            divisionDtos
        ));
    }

    @GetMapping("/{tournamentId}/brackets/{divisionRunId}")
    public ResponseEntity<Map<String, Object>> getPublicBracket(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId
    ) {
        DivisionRun bracket = divisionRunRepository.findById(divisionRunId)
            .filter(b -> b.getTournamentId().equals(tournamentId) && b.isActive())
            .orElseThrow(() -> new IllegalArgumentException("Bracket not found"));
        List<PublicCompetitorDto> comps = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(divisionRunId)
            .stream().map(this::toPublicCompetitor).toList();
        List<PublicMatchSummaryDto> matches = matchOrHeatRepository
            .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(divisionRunId)
            .stream().map(this::toPublicMatch).toList();

        Map<String, Object> rich = new LinkedHashMap<>(
            bracketService.buildRichDivisionPayload(bracket.getOrgId(), bracket, true)
        );
        rich.put("bracketId", bracket.getId());
        rich.put("name", bracket.getDisplayName() != null ? bracket.getDisplayName() : bracket.getName());
        rich.put("status", bracket.getStatus());
        rich.put("bracketType", bracket.getBracketType());
        rich.put("exhibition", bracket.isExhibition());
        rich.put("competitors", comps);
        rich.put("matches", matches);
        return ResponseEntity.ok(rich);
    }

    @GetMapping({
        "/{tournamentId}/brackets/{divisionRunId}/standings",
        "/{tournamentId}/divisions/{divisionRunId}/standings"
    })
    public ResponseEntity<Map<String, Object>> getPublicStandings(
        @PathVariable UUID tournamentId,
        @PathVariable UUID divisionRunId
    ) {
        DivisionRun bracket = divisionRunRepository.findById(divisionRunId)
            .filter(b -> b.getTournamentId().equals(tournamentId) && b.isActive())
            .orElseThrow(() -> new IllegalArgumentException("Bracket not found"));
        return ResponseEntity.ok(bracketService.computeGroupStandingsInternal(bracket.getOrgId(), bracket, true));
    }

    @GetMapping("/{tournamentId}/rings/{ringId}/scoreboard")
    public ResponseEntity<Map<String, Object>> getPublicRingScoreboard(
        @PathVariable UUID tournamentId,
        @PathVariable UUID ringId
    ) {
        Tournament tournament = tournamentRepository.findById(tournamentId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));
        Ring ring = ringRepository.findById(ringId)
            .filter(r -> r.getTournamentId().equals(tournamentId))
            .orElseThrow(() -> new IllegalArgumentException("Ring not found"));
        long latestSeq = scoreEventRepository.findMaxSeqNoByTournamentId(tournamentId);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tournamentId", tournament.getId());
        body.put("tournamentName", tournament.getName());
        body.put("ringId", ring.getId());
        body.put("ringName", ring.getName());
        body.put("ringStatus", ring.getStatus());
        body.put("broadcastBanner", tournament.getSettingsJson() != null && tournament.getSettingsJson().has("broadcastBanner")
            ? tournament.getSettingsJson().get("broadcastBanner").asString(null) : null);
        body.put("terminology", tournament.getSettingsJson() != null ? tournament.getSettingsJson().get("terminology") : null);
        body.put("latestSeqNo", latestSeq);

        if (ring.getActiveDivisionRunId() != null) {
            DivisionRun activeDiv = divisionRunRepository.findById(ring.getActiveDivisionRunId()).orElse(null);
            if (activeDiv != null) {
                Map<String, Object> rich = bracketService.buildRichDivisionPayload(tournament.getOrgId(), activeDiv, true);
                body.putAll(rich);
                body.put("activeDivisionRunId", activeDiv.getId());
                body.put("divisionName", activeDiv.getDisplayName() != null ? activeDiv.getDisplayName() : activeDiv.getName());
                body.put("declarationsLocked", activeDiv.isDeclarationsLocked());
                body.put("declarationsLockedAtUtc", activeDiv.getDeclarationsLockedAtUtc());
                List<MatchOrHeat> matches = matchOrHeatRepository
                    .findByDivisionRunIdOrderByMatchOrderAscRoundNumberAscPositionInRoundAsc(activeDiv.getId());
                PublicMatchSummaryDto activeMatch = matches.stream()
                    .filter(m -> "LIVE".equals(m.getStatus()) || "STAGED".equals(m.getStatus()))
                    .findFirst()
                    .or(() -> matches.stream().filter(m -> "PENDING".equals(m.getStatus())).findFirst())
                    .map(this::toPublicMatch)
                    .orElse(null);
                body.put("activeMatch", activeMatch);
            }
        }
        return ResponseEntity.ok(body);
    }

    @GetMapping("/{tournamentId}/results")
    public ResponseEntity<List<Map<String, Object>>> getPublicResults(
        @PathVariable UUID tournamentId,
        @RequestParam(defaultValue = "false") boolean includeExhibition
    ) {
        Tournament tournament = tournamentRepository.findById(tournamentId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));
        List<DivisionRun> brackets = divisionRunRepository.findByTournamentIdOrderBySequenceOrderAsc(tournamentId).stream()
            .filter(b -> b.isActive() && (includeExhibition || !b.isExhibition()))
            .toList();
        if (brackets.isEmpty()) return ResponseEntity.ok(List.of());

        Map<UUID, DivisionRun> bracketMap = brackets.stream().collect(Collectors.toMap(DivisionRun::getId, Function.identity()));
        Map<UUID, String> publicNamesByPerson = new java.util.HashMap<>();
        for (DivisionRun b : brackets) {
            for (CompetitorEntry ce : competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(b.getId())) {
                if (ce.getPersonId() != null) {
                    publicNamesByPerson.putIfAbsent(ce.getPersonId(), ce.getPublicDisplayName());
                }
            }
        }
        List<BracketResult> results = bracketResultRepository.findByDivisionRunIdInAndOrgIdOrderByPlacementAsc(
            brackets.stream().map(DivisionRun::getId).toList(), tournament.getOrgId());

        return ResponseEntity.ok(results.stream().map(r -> {
            DivisionRun b = bracketMap.get(r.getDivisionRunId());
            return Map.<String, Object>of(
                "divisionRunId", r.getDivisionRunId(),
                "bracketName", b != null ? (b.getDisplayName() != null ? b.getDisplayName() : b.getName()) : "",
                "placement", r.getPlacement(),
                "publicDisplayName", publicNamesByPerson.getOrDefault(r.getPersonId(), "Competitor")
            );
        }).toList());
    }

    @GetMapping("/{tournamentId}/rings/{ringId}/board")
    public ResponseEntity<PublicRingBoardDto> getRingBoard(@PathVariable UUID tournamentId, @PathVariable UUID ringId) {
        Tournament tournament = tournamentRepository.findById(tournamentId)
            .orElseThrow(() -> new IllegalArgumentException("Tournament not found"));
        Ring ring = ringRepository.findById(ringId)
            .filter(r -> r.getTournamentId().equals(tournamentId))
            .orElseThrow(() -> new IllegalArgumentException("Ring not found"));
        List<DivisionRun> divisions = divisionRunRepository.findByTournamentIdOrderBySequenceOrderAsc(tournamentId);
        Map<UUID, EventConfig> configs = eventConfigRepository.findByOrgIdOrderByNameAsc(tournament.getOrgId())
            .stream().collect(Collectors.toMap(EventConfig::getId, Function.identity()));
        long latestSeq = scoreEventRepository.findMaxSeqNoByTournamentId(tournamentId);

        return ResponseEntity.ok(buildRingBoard(tournament, ring, divisions, configs, latestSeq));
    }

    @GetMapping(value = "/{tournamentId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
        @PathVariable UUID tournamentId,
        @RequestHeader(value = "Last-Event-ID", required = false) Long lastEventId,
        @RequestParam(value = "afterSeq", required = false) Long afterSeq
    ) {
        Long effectiveSeq = lastEventId != null ? lastEventId : afterSeq;
        return sseService.subscribe(tournamentId, effectiveSeq);
    }

    private PublicRingBoardDto buildRingBoard(
        Tournament tournament,
        Ring ring,
        List<DivisionRun> divisions,
        Map<UUID, EventConfig> configs,
        long latestSeq
    ) {
        DivisionRun activeDiv = ring.getActiveDivisionRunId() != null
            ? divisions.stream().filter(d -> d.getId().equals(ring.getActiveDivisionRunId())).findFirst().orElse(null)
            : null;
        EventConfig cfg = activeDiv != null ? configs.get(activeDiv.getEventConfigId()) : null;

        PublicMatchSummaryDto activeMatch = null;
        List<PublicMatchSummaryDto> divisionMatches = List.of();
        List<PublicCompetitorDto> onDeck = List.of();
        List<PublicCompetitorDto> inTheHole = List.of();

        if (activeDiv != null) {
            List<MatchOrHeat> matches = matchOrHeatRepository.findByDivisionRunIdOrderByRoundNumberAscPositionInRoundAsc(activeDiv.getId());
            divisionMatches = matches.stream().map(this::toPublicMatch).toList();
            activeMatch = matches.stream()
                .filter(m -> "LIVE".equals(m.getStatus()) || "STAGED".equals(m.getStatus()))
                .findFirst()
                .or(() -> matches.stream().filter(m -> "PENDING".equals(m.getStatus())).findFirst())
                .map(this::toPublicMatch)
                .orElse(null);

            List<CompetitorEntry> comps = competitorEntryRepository.findByDivisionRunIdOrderBySeedAsc(activeDiv.getId());
            onDeck = comps.stream().filter(c -> "ON_DECK".equals(c.getStatus())).map(this::toPublicCompetitor).toList();
            inTheHole = comps.stream().filter(c -> "CHECKED_IN".equals(c.getStatus())).limit(4).map(this::toPublicCompetitor).toList();
        }

        String banner = tournament.getSettingsJson() != null && tournament.getSettingsJson().has("broadcastBanner")
            ? tournament.getSettingsJson().get("broadcastBanner").asString(null)
            : null;
        tools.jackson.databind.JsonNode terminology = tournament.getSettingsJson() != null
            ? tournament.getSettingsJson().get("terminology")
            : null;

        Division activeDivisionEntity = (activeDiv != null && activeDiv.getDivisionId() != null)
            ? divisionRepository.findByIdAndOrgId(activeDiv.getDivisionId(), tournament.getOrgId()).orElse(null)
            : null;
        tools.jackson.databind.JsonNode resolvedRulesJson = activeDiv != null
            ? effectiveRulesResolver.resolveJsonForDivisionRun(cfg, activeDivisionEntity, activeDiv)
            : (cfg != null ? effectiveRulesResolver.normalizeToV2Json(cfg.getRulesJson(), cfg.getScoringEngineType(), cfg.getScoreboardTemplate(), null) : null);

        return new PublicRingBoardDto(
            tournament.getId(),
            tournament.getName(),
            ring.getId(),
            ring.getName(),
            ring.getStatus(),
            activeDiv != null ? activeDiv.getId() : null,
            activeDiv != null ? activeDiv.getName() : null,
            cfg != null ? cfg.getScoreboardTemplate() : "SPARRING_MATCH",
            resolvedRulesJson,
            activeMatch,
            divisionMatches,
            onDeck,
            inTheHole,
            banner,
            terminology,
            latestSeq,
            activeDiv != null && activeDiv.isDeclarationsLocked(),
            activeDiv != null ? activeDiv.getDeclarationsLockedAtUtc() : null
        );
    }

    private PublicCompetitorDto toPublicCompetitor(CompetitorEntry c) {
        return new PublicCompetitorDto(
            c.getId(),
            c.getCompetitorNumber(),
            c.getPublicDisplayName(),
            c.getClubOrTeam(),
            c.getSeed(),
            c.getStatus()
        );
    }

    private PublicMatchSummaryDto toPublicMatch(MatchOrHeat m) {
        com.kahua.tournament.service.MatchParticipantsHelper.normalizeMatch(m, objectMapper);
        return new PublicMatchSummaryDto(
            m.getId(),
            m.getRoundNumber(),
            m.getPositionInRound(),
            m.getNextMatchId(),
            m.getStatus(),
            com.kahua.tournament.service.MatchParticipantsHelper.sanitizeForPublic(m.getParticipantsJson(), objectMapper),
            m.getClockStateJson()
        );
    }
}
