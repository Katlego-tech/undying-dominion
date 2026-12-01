package com.undyingdominion.persistence;

import com.undyingdominion.story.Campaign;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * Identifies a campaign's files: the SHA-256 of {@code campaign.json} followed by each chapter's map, in
 * chapter order. A save made against different files would rebuild onto creatures and maps that no
 * longer match, so resuming checks it. A {@code "next"} naming the arc that follows is left out: it
 * changes nothing a save rebuilds onto, so adding one never refuses saves made before it
 * (docs/design/modes.md §12.1).
 */
public final class CampaignFingerprint {

    private CampaignFingerprint() {
    }

    public static String of(Campaign campaign) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every JDK provides SHA-256", e);
        }
        digest.update(withoutNext(Files.readAllBytes(campaign.folder().resolve("campaign.json"))));
        for (Campaign.Chapter chapter : campaign.chapters()) {
            digest.update(Files.readAllBytes(campaign.folder().resolve(chapter.mapFile())));
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** A {@code "next": "…"} member on a line of its own, with the line break before it and its comma. */
    private static final Pattern NEXT_LINE = Pattern.compile(
            "\\R[ \\t]*\"next\"[ \\t]*:[ \\t]*\"(?:[^\"\\\\]|\\\\.)*\"[ \\t]*,"
            + "|,[ \\t]*\\R[ \\t]*\"next\"[ \\t]*:[ \\t]*\"(?:[^\"\\\\]|\\\\.)*\"(?=\\s*})");

    /** The file as it was before its top-level {@code next} line was added; unchanged when it has none. */
    private static byte[] withoutNext(byte[] file) {
        String text = new String(file, StandardCharsets.UTF_8);
        if (!new JSONObject(text).has("next")) return file;
        return NEXT_LINE.matcher(text).replaceFirst("").getBytes(StandardCharsets.UTF_8);
    }
}
