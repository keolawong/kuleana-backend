package com.kahua.tournament.service;

import com.kahua.tournament.entity.ScoreEvent;
import com.kahua.tournament.repository.ScoreEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Service
@RequiredArgsConstructor
@Slf4j
public class TournamentSseService {

    private final ScoreEventRepository scoreEventRepository;
    private final Map<UUID, List<SseEmitter>> emittersByTournament = new ConcurrentHashMap<>();

    public SseEmitter subscribe(UUID tournamentId, Long afterSeq) {
        SseEmitter emitter = new SseEmitter(0L);
        emittersByTournament.computeIfAbsent(tournamentId, k -> new CopyOnWriteArrayList<>()).add(emitter);

        Runnable remove = () -> {
            List<SseEmitter> list = emittersByTournament.get(tournamentId);
            if (list != null) {
                list.remove(emitter);
            }
        };
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(e -> remove.run());

        if (afterSeq != null && afterSeq >= 0) {
            List<ScoreEvent> missed = scoreEventRepository.findByTournamentIdAndSeqNoGreaterThanOrderBySeqNoAsc(tournamentId, afterSeq);
            for (ScoreEvent ev : missed) {
                sendEvent(emitter, ev);
            }
        }
        return emitter;
    }

    public void broadcast(ScoreEvent event) {
        List<SseEmitter> list = emittersByTournament.get(event.getTournamentId());
        if (list == null || list.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : list) {
            sendEvent(emitter, event);
        }
    }

    public void broadcastBracketEvent(UUID tournamentId, String eventName, Map<String, Object> data) {
        List<SseEmitter> list = emittersByTournament.get(tournamentId);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                emitter.send(SseEmitter.event().name(eventName).data(data));
            } catch (IOException e) {
                emitter.complete();
            }
        }
    }

    private void sendEvent(SseEmitter emitter, ScoreEvent event) {
        try {
            emitter.send(SseEmitter.event()
                .id(String.valueOf(event.getSeqNo()))
                .name("score-event")
                .data(Map.of(
                    "id", event.getId(),
                    "tournamentId", event.getTournamentId(),
                    "ringId", event.getRingId() != null ? event.getRingId().toString() : "",
                    "matchId", event.getMatchId() != null ? event.getMatchId().toString() : "",
                    "seqNo", event.getSeqNo(),
                    "eventType", event.getEventType(),
                    "payload", event.getPayloadJson(),
                    "createdAtUtc", event.getCreatedAtUtc().toString()
                )));
        } catch (IOException e) {
            emitter.complete();
        }
    }

    @Scheduled(fixedRate = 15000)
    public void sendHeartbeats() {
        emittersByTournament.forEach((tournamentId, emitters) -> {
            for (SseEmitter emitter : emitters) {
                try {
                    emitter.send(SseEmitter.event().comment("heartbeat"));
                } catch (IOException e) {
                    emitter.complete();
                }
            }
        });
    }
}
