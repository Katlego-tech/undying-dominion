package com.undyingdominion.story;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A campaign's {@code next}: the arc that follows its last chapter (docs/design/modes.md §12.1). */
class CampaignNextTest {

    @TempDir
    Path dir;

    /** The {@code campaigns/arcs} fixture: a two-chapter first arc whose {@code next} is the second. */
    static Path arc(String name) {
        try {
            return Path.of(CampaignNextTest.class.getResource("/campaigns/arcs/" + name + "/campaign.json").toURI()).getParent();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aNextThatLoadsIsCarriedWithTheCampaign() throws Exception {
        Campaign first = Campaign.load(arc("first"));

        assertNotNull(first.next(), "the first arc names the second");
        assertEquals("A Second Arc", first.next().title());
        assertEquals(2, first.next().chapters().size());
        assertEquals(4, first.next().chapters().get(0).startLevel());
        assertEquals(arc("second").toAbsolutePath().normalize(), first.next().folder().toAbsolutePath().normalize());
        assertNull(first.next().next(), "the second arc names none");
    }

    @Test
    void aCampaignWithoutANextHasNone() throws Exception {
        assertNull(Campaign.load(ChapterRunTest.folder()).next());
    }

    @Test
    void aNextThatIsNotThereIsTreatedAsAbsent() throws Exception {
        Path folder = arcCopy("lonely", "../nowhere");

        assertNull(Campaign.load(folder).next(), "a next that doesn't exist loads as none, never a crash");
    }

    @Test
    void aNextThatWontLoadIsTreatedAsAbsent() throws Exception {
        Path folder = arcCopy("hopeful", "../broken");
        Files.createDirectories(dir.resolve("broken"));
        Files.writeString(dir.resolve("broken/campaign.json"), "{\"title\": \"Broken\", \"chapters\": [");

        assertNull(Campaign.load(folder).next(), "a next that won't load loads as none, never a crash");
    }

    @Test
    void aNextThatLeadsBackToAnEarlierArcIsCutOff() throws Exception {
        arcCopy("there", "../back");
        Path back = arcCopy("back", "../there");

        Campaign campaign = Campaign.load(back);

        assertEquals("there", campaign.next().folder().getFileName().toString());
        assertNull(campaign.next().next(), "the arc that would loop back to the first has no next");
    }

    /** The first arc's files in {@code dir/name}, its {@code next} set to {@code next}. */
    private Path arcCopy(String name, String next) throws IOException {
        Path folder = dir.resolve(name);
        Files.createDirectories(folder.resolve("maps"));
        Files.copy(arc("first").resolve("maps/yard.properties"), folder.resolve("maps/yard.properties"));
        String json = Files.readString(arc("first").resolve("campaign.json"))
                .replace("\"next\": \"../second\"", "\"next\": \"" + next + "\"");
        Files.writeString(folder.resolve("campaign.json"), json);
        return folder;
    }
}
