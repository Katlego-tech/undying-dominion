package com.undyingdominion.net;

import com.undyingdominion.Logs;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * What players' browsers report through {@code POST /log} (docs/design/logging.md §6), written one line
 * per entry to {@code client.log}. Everything in a body is untrusted: it is size-checked before it is
 * read, shape-checked, and every string has its control characters and line breaks made spaces, so an
 * entry is always one line and nothing a client sends can reach the console.
 */
public final class ClientLog {

    public static final int OK = 204;
    public static final int BAD = 400;
    public static final int TOO_LARGE = 413;
    public static final int TOO_MANY = 429;

    /** The largest body read, in bytes. */
    public static final int MAX_BYTES = 16 * 1024;
    static final int MAX_ENTRIES = 50;
    static final int MAX_POSTS_PER_MINUTE = 60;
    static final int MAX_DATA = 500;
    private static final int MAX_NAME = 32;
    private static final long MINUTE_NANOS = 60_000_000_000L;
    private static final long CLOCK_SKEW_MILLIS = 2_000;
    /** Beyond this many addresses, those whose minute is over are forgotten. */
    private static final int ADDRESSES_KEPT = 1024;

    private static final Pattern SESSION = Pattern.compile("[a-z0-9]{6,16}");
    private static final Pattern EVENT = Pattern.compile("[a-z0-9-]{1,40}");
    /** Control characters (C0, DEL, C1, which holds NEL) and the Unicode line and paragraph separators. */
    private static final Pattern UNSAFE = Pattern.compile("[\\p{Cc}\\u2028\\u2029]");
    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX");

    private final Logger log;
    private final LongSupplier nanoClock;
    private final LongSupplier wallClock;
    private final Map<String, long[]> posts = new HashMap<>();

    public ClientLog() {
        this(LoggerFactory.getLogger(Logs.CLIENT), System::nanoTime, System::currentTimeMillis);
    }

    ClientLog(Logger log, LongSupplier nanoClock, LongSupplier wallClock) {
        this.log = log;
        this.nanoClock = nanoClock;
        this.wallClock = wallClock;
    }

    /**
     * Takes one post from {@code address}: the answer to send back, 204, 400, 413 or 429. With no log
     * folder ({@code --log-dir none}) every post of an allowed size is answered 204 and dropped.
     */
    public int accept(String address, String body) {
        if (body == null || body.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) return TOO_LARGE;
        if (!allowed(address)) return TOO_MANY;
        if (Logs.dir() == null) return OK;

        JSONObject post;
        try {
            post = new JSONObject(body);
        } catch (JSONException e) {
            return BAD;
        }
        if (!(post.opt("session") instanceof String session) || !SESSION.matcher(session).matches()) return BAD;
        Object rawName = post.opt("name");
        if (rawName != null && rawName != JSONObject.NULL && !(rawName instanceof String)) return BAD;
        String name = rawName instanceof String given && !clean(given).isBlank() ? cut(clean(given).trim(), MAX_NAME) : "-";
        if (!(post.opt("entries") instanceof JSONArray entries) || entries.length() > MAX_ENTRIES) return BAD;

        StringBuilder[] lines = new StringBuilder[entries.length()];
        boolean[] errors = new boolean[entries.length()];
        String who = clean(address) + " " + session + " " + name.replace(' ', '_');
        long now = wallClock.getAsLong();
        for (int i = 0; i < entries.length(); i++) {
            if (!(entries.opt(i) instanceof JSONObject entry)) return BAD;
            if (!(entry.opt("t") instanceof Number t)) return BAD;
            if (!(entry.opt("level") instanceof String level) || !(level.equals("info") || level.equals("error"))) return BAD;
            if (!(entry.opt("event") instanceof String event) || !EVENT.matcher(event).matches()) return BAD;
            Object data = entry.opt("data");
            StringBuilder line = new StringBuilder(who).append(' ').append(event);
            if (data != null && data != JSONObject.NULL) line.append(' ').append(cut(clean(String.valueOf(data)), MAX_DATA));
            long at = t.longValue();
            if (Math.abs(at - now) > CLOCK_SKEW_MILLIS) {
                try {
                    line.append(" at=").append(AT.format(OffsetDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault())));
                } catch (DateTimeException e) {
                    return BAD;  // a time no calendar holds
                }
            }
            lines[i] = line;
            errors[i] = level.equals("error");
        }
        // Only a post that is whole is written, so a bad entry late in it leaves no half behind.
        for (int i = 0; i < lines.length; i++) {
            if (errors[i]) log.error("{}", lines[i]);
            else log.info("{}", lines[i]);
        }
        return OK;
    }

    /** Counts a post against its address's minute; false once it is over the limit. */
    private synchronized boolean allowed(String address) {
        long now = nanoClock.getAsLong();
        if (posts.size() > ADDRESSES_KEPT) posts.values().removeIf(window -> now - window[0] >= MINUTE_NANOS);
        long[] window = posts.computeIfAbsent(address, a -> new long[] {now, 0});
        if (now - window[0] >= MINUTE_NANOS) {
            window[0] = now;
            window[1] = 0;
        }
        return ++window[1] <= MAX_POSTS_PER_MINUTE;
    }

    /** Every control character and line break made a space, so the text stays on its line. */
    static String clean(String text) {
        return text == null ? "" : UNSAFE.matcher(text).replaceAll(" ");
    }

    private static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }
}
