package com.kahua.tracker.util;

import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * RFC 9562 UUIDv7 generator providing time-ordered, monotonically increasing UUIDs
 * for B-tree locality on high-volume partitioned PostgreSQL tables.
 */
public final class UuidV7 {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final AtomicLong LAST_TIMESTAMP_AND_SEQ = new AtomicLong(0L);

    private UuidV7() {}

    public static UUID generate() {
        long nowMs = System.currentTimeMillis() & 0xFFFFFFFFFFFFL;
        long randA;

        while (true) {
            long prev = LAST_TIMESTAMP_AND_SEQ.get();
            long prevMs = prev >>> 12;
            long prevSeq = prev & 0xFFFL;

            long nextMs;
            long nextSeq;
            if (nowMs > prevMs) {
                nextMs = nowMs;
                nextSeq = RANDOM.nextInt(0x800) & 0xFFFL;
            } else {
                nextMs = prevMs;
                nextSeq = (prevSeq + 1) & 0xFFFL;
                if (nextSeq == 0) {
                    nextMs = prevMs + 1;
                }
            }

            long next = (nextMs << 12) | nextSeq;
            if (LAST_TIMESTAMP_AND_SEQ.compareAndSet(prev, next)) {
                nowMs = nextMs;
                randA = nextSeq;
                break;
            }
        }

        long msb = (nowMs << 16) | 0x7000L | (randA & 0x0FFFL);
        long lsb = (RANDOM.nextLong() & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(msb, lsb);
    }

    /**
     * Converts a UUID to an ltree-safe label by replacing hyphens with underscores.
     */
    public static String toLtreeLabel(UUID id) {
        return id.toString().replace('-', '_');
    }
}
