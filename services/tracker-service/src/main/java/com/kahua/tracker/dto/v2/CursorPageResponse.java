package com.kahua.tracker.dto.v2;

import java.util.List;
import java.util.Map;

/**
 * Standard keyset-paginated response envelope for all v2 list endpoints.
 * Eliminates OFFSET pagination and unbounded list queries.
 */
public record CursorPageResponse<T>(
        List<T> items,
        String nextCursor,
        long approxTotal,
        Map<String, Map<String, Long>> facetCounts
) {
    public static <T> CursorPageResponse<T> of(List<T> items, String nextCursor, long approxTotal) {
        return new CursorPageResponse<>(items, nextCursor, approxTotal, Map.of());
    }
}
