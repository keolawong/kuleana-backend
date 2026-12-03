package com.kahua.tournament.service;

import com.kahua.tournament.repository.ModuleCompetitorRepository;
import com.kahua.tournament.repository.PersonRepository;
import com.kahua.tournament.repository.PersonRepository.EnrichedPersonProjection;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

@Service
@RequiredArgsConstructor
public class PersonQueryService {

    public record ETagResult<T>(T payload, String etag) {}

    private final PersonRepository personRepository;
    private final ModuleCompetitorRepository moduleCompetitorRepository;

    @Transactional(readOnly = true)
    public ETagResult<Map<String, Object>> listPersonsPage(
        UUID orgId,
        UUID tournamentId,
        String query,
        int page,
        int size
    ) {
        String trimmedQ = query == null ? "" : query.trim();
        Page<EnrichedPersonProjection> personPage = personRepository.findEnrichedActivePage(
            orgId, trimmedQ, PageRequest.of(page, size)
        );
        List<Map<String, Object>> items = attachEvents(orgId, tournamentId, personPage.getContent());
        Map<String, Object> body = Map.of(
            "items", items,
            "page", personPage.getNumber(),
            "size", personPage.getSize(),
            "totalElements", personPage.getTotalElements(),
            "totalPages", personPage.getTotalPages()
        );
        String etag = computeWeakEtag(personPage.getTotalElements(), personPage.getNumber(), personPage.getSize(), items);
        return new ETagResult<>(body, etag);
    }

    @Transactional(readOnly = true)
    public ETagResult<List<Map<String, Object>>> listPersonsAll(
        UUID orgId,
        UUID tournamentId,
        String query
    ) {
        String trimmedQ = query == null ? "" : query.trim();
        List<EnrichedPersonProjection> rows = personRepository.findEnrichedActiveList(orgId, trimmedQ);
        List<Map<String, Object>> items = attachEvents(orgId, tournamentId, rows);
        String etag = computeWeakEtag(items.size(), 0, items.size(), items);
        return new ETagResult<>(items, etag);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getPerson(UUID orgId, UUID tournamentId, UUID personId) {
        EnrichedPersonProjection row = personRepository.findEnrichedByIdAndOrgId(personId, orgId)
            .orElseThrow(() -> new IllegalArgumentException("Person not found"));
        return attachEvents(orgId, tournamentId, List.of(row)).get(0);
    }

    private List<Map<String, Object>> attachEvents(
        UUID orgId,
        UUID tournamentId,
        List<EnrichedPersonProjection> rows
    ) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<UUID> personIds = rows.stream().map(EnrichedPersonProjection::getId).toList();
        Map<UUID, List<Map<String, Object>>> eventsByPerson = new HashMap<>(personIds.size() * 2);
        for (Object[] evRow : moduleCompetitorRepository.findActiveEventsForPersons(orgId, personIds, tournamentId)) {
            UUID personId = (UUID) evRow[0];
            Map<String, Object> ev = new LinkedHashMap<>(4);
            ev.put("id", evRow[1]);
            ev.put("name", evRow[2]);
            ev.put("displayName", evRow[3]);
            ev.put("tournamentId", evRow[4]);
            eventsByPerson.computeIfAbsent(personId, k -> new ArrayList<>()).add(ev);
        }

        List<Map<String, Object>> result = new ArrayList<>(rows.size());
        for (EnrichedPersonProjection p : rows) {
            Map<String, Object> map = new LinkedHashMap<>(22);
            map.put("id", p.getId());
            map.put("orgId", p.getOrgId());
            map.put("sourceSubmissionId", p.getSourceSubmissionId());
            map.put("schoolId", p.getSchoolId());
            map.put("schoolName", p.getSchoolName());
            map.put("rankId", p.getRankId());
            map.put("rankName", p.getRankName());
            map.put("genderItemId", p.getGenderItemId());
            map.put("genderName", p.getGenderName());
            map.put("firstName", p.getFirstName());
            map.put("lastName", p.getLastName());
            map.put("email", p.getEmail());
            map.put("dateOfBirth", p.getDateOfBirth());
            map.put("weight", p.getWeight());
            map.put("height", p.getHeight());
            map.put("membershipId", p.getMembershipId());
            map.put("isActive", p.getIsActive());
            map.put("infoChangedAckAtUtc", p.getInfoChangedAckAtUtc());
            map.put("createdAtUtc", p.getCreatedAtUtc());
            map.put("updatedAtUtc", p.getUpdatedAtUtc());
            map.put("events", eventsByPerson.getOrDefault(p.getId(), List.of()));
            result.add(map);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static String computeWeakEtag(long total, int page, int size, List<Map<String, Object>> items) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((total + "|" + page + "|" + size + "|").getBytes(StandardCharsets.UTF_8));
            for (Map<String, Object> item : items) {
                md.update(String.valueOf(item.get("id")).getBytes(StandardCharsets.UTF_8));
                md.update((byte) ':');
                md.update(String.valueOf(item.get("updatedAtUtc")).getBytes(StandardCharsets.UTF_8));
                md.update((byte) ':');
                md.update(String.valueOf(item.get("schoolName")).getBytes(StandardCharsets.UTF_8));
                md.update((byte) ':');
                md.update(String.valueOf(item.get("rankName")).getBytes(StandardCharsets.UTF_8));
                List<Map<String, Object>> evs = (List<Map<String, Object>>) item.get("events");
                if (evs != null) {
                    for (Map<String, Object> ev : evs) {
                        md.update((byte) ',');
                        md.update(String.valueOf(ev.get("id")).getBytes(StandardCharsets.UTF_8));
                    }
                }
                md.update((byte) ';');
            }
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return "W/\"" + hex + "\"";
        } catch (Exception e) {
            return "W/\"" + total + "-" + page + "-" + items.size() + "\"";
        }
    }
}
