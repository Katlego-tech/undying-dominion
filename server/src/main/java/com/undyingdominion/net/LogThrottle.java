package com.undyingdominion.net;

import org.slf4j.Logger;

import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Keeps one client from filling the log files with lines it can trigger at will (docs/design/logging.md §6).
 * Each key may write {@value #LIMIT} lines in a {@value #WINDOW_SECONDS}-second window; the rest are dropped and
 * counted, and the first line allowed after the window resets is preceded by one warning saying how many were
 * not logged. Thread-safe, bounded, and it never throws.
 */
final class LogThrottle {

    static final int LIMIT = 20;
    static final long WINDOW_SECONDS = 60;
    static final int MAX_KEYS = 1024;
    private static final long WINDOW_NANOS = WINDOW_SECONDS * 1_000_000_000L;
    private static final long IDLE_NANOS = 120L * 1_000_000_000L;

    private static final class Entry {
        long windowStart;
        long lastSeen;
        int written;
        int dropped;
    }

    private final LongSupplier nanos;
    private final Map<String, Entry> entries = new HashMap<>();

    LogThrottle() {
        this(System::nanoTime);
    }

    LogThrottle(LongSupplier nanos) {
        this.nanos = nanos;
    }

    /**
     * Whether a line for {@code key} may be written now. When a new window opens after lines were dropped,
     * the "more lines not logged" warning is written to {@code log} first.
     */
    boolean allow(String key, Logger log) {
        int missed = 0;
        boolean allowed;
        try {
            synchronized (this) {
                long now = nanos.getAsLong();
                if (entries.size() > MAX_KEYS) entries.values().removeIf(e -> now - e.lastSeen > IDLE_NANOS);
                Entry e = entries.computeIfAbsent(key, k -> {
                    Entry fresh = new Entry();
                    fresh.windowStart = now;
                    return fresh;
                });
                e.lastSeen = now;
                if (now - e.windowStart >= WINDOW_NANOS) {
                    missed = e.dropped;
                    e.windowStart = now;
                    e.written = 0;
                    e.dropped = 0;
                }
                if (e.written < LIMIT) {
                    e.written++;
                    allowed = true;
                } else {
                    e.dropped++;
                    allowed = false;
                }
            }
            if (missed > 0 && allowed) log.warn("{}: {} more lines not logged", GameServer.oneLine(key), missed);
            return allowed;
        } catch (RuntimeException e) {
            return true;
        }
    }
}
