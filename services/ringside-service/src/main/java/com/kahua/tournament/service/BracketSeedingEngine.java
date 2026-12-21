package com.kahua.tournament.service;

import org.springframework.stereotype.Component;

import java.util.*;

/**
 * O(N log N) Top-Down Recursive Binary Subtree Partitioning + Parity-Alternating 2-Coloring
 * across School -> City -> State -> seeded Random.
 *
 * Guarantees:
 * - Zero BYE vs BYE matches in Round 1.
 * - Zero byes in Round >= 2 (every competitor receives at most 1 Round-1 bye).
 * - Null/blank school, city, and state values receive unique synthetic keys so unaffiliated
 *   athletes are never falsely grouped together.
 */
@Component
public class BracketSeedingEngine {

    public record SeedingCandidate(
        UUID id,
        String displayName,
        String school,
        String city,
        String state,
        int randomTieBreaker
    ) {}

    public record SeedingResult(
        int bracketSize,
        List<SeedingCandidate> orderedSeeds,
        List<SeedingCandidate> round1Slots
    ) {}

    public SeedingResult seed(List<SeedingCandidate> candidates, long randomSeed) {
        if (candidates == null || candidates.isEmpty()) {
            return new SeedingResult(0, List.of(), List.of());
        }
        if (candidates.size() == 1) {
            SeedingCandidate single = candidates.getFirst();
            return new SeedingResult(1, List.of(single), List.of(single));
        }

        Random rng = new Random(randomSeed);
        List<SeedingCandidate> withTieBreakers = new ArrayList<>(candidates.size());
        for (SeedingCandidate c : candidates) {
            int tie = c.randomTieBreaker() != 0 ? c.randomTieBreaker() : rng.nextInt();
            withTieBreakers.add(new SeedingCandidate(
                c.id(),
                c.displayName(),
                c.school(),
                c.city(),
                c.state(),
                tie
            ));
        }

        // O(N log N) single sort by (schoolKey, cityKey, stateKey, randomTieBreaker, id)
        withTieBreakers.sort(Comparator
            .comparing((SeedingCandidate c) -> normalizedKey(c.school(), "__NO_SCHOOL_", c.id()))
            .thenComparing(c -> normalizedKey(c.city(), "__NO_CITY_", c.id()))
            .thenComparing(c -> normalizedKey(c.state(), "__NO_STATE_", c.id()))
            .thenComparingInt(SeedingCandidate::randomTieBreaker)
            .thenComparing(c -> c.id() != null ? c.id().toString() : ""));

        int n = withTieBreakers.size();
        int bracketSize = 1;
        while (bracketSize < n) {
            bracketSize <<= 1;
        }

        List<SeedingCandidate> round1Slots = new ArrayList<>(bracketSize);
        partition(withTieBreakers, bracketSize, round1Slots);

        List<SeedingCandidate> orderedSeeds = new ArrayList<>(n);
        for (SeedingCandidate slot : round1Slots) {
            if (slot != null) {
                orderedSeeds.add(slot);
            }
        }

        return new SeedingResult(bracketSize, orderedSeeds, round1Slots);
    }

    private void partition(List<SeedingCandidate> sortedGroup, int capacity, List<SeedingCandidate> outSlots) {
        if (capacity == 2) {
            if (sortedGroup.size() == 2) {
                outSlots.add(sortedGroup.get(0));
                outSlots.add(sortedGroup.get(1));
            } else if (sortedGroup.size() == 1) {
                outSlots.add(sortedGroup.get(0));
                outSlots.add(null); // Round-1 BYE
            } else {
                // Unreachable when root N > P/2, kept for defensive completeness
                outSlots.add(null);
                outSlots.add(null);
            }
            return;
        }

        int n = sortedGroup.size();
        int leftCapacity = capacity / 2;
        List<SeedingCandidate> left = new ArrayList<>((n + 1) / 2);
        List<SeedingCandidate> right = new ArrayList<>(n / 2);

        // Parity-Alternating 2-Coloring: even indices -> left (ceil(n/2)), odd indices -> right (floor(n/2))
        for (int i = 0; i < n; i++) {
            if ((i & 1) == 0) {
                left.add(sortedGroup.get(i));
            } else {
                right.add(sortedGroup.get(i));
            }
        }

        partition(left, leftCapacity, outSlots);
        partition(right, leftCapacity, outSlots);
    }

    private static String normalizedKey(String raw, String nullPrefix, UUID id) {
        if (raw == null || raw.isBlank()) {
            return nullPrefix + (id != null ? id.toString() : UUID.randomUUID().toString());
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }
}
