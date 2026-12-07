package com.undyingdominion.net;

import com.undyingdominion.Dominion;
import com.undyingdominion.ServerOptions;
import com.undyingdominion.game.UnitType;
import com.undyingdominion.game.Unit;
import com.undyingdominion.world.Position;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The host's {@code dump} names whose every unit is: a player's, the wild's, the allies' or a rival team's (allies.md §7). */
class AdminConsoleTest {

    @TempDir
    Path dir;

    private Dominion dominion;
    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

    @AfterEach
    void stop() {
        if (dominion != null) dominion.close();
    }

    @Test
    void theDumpNamesAlliesAndRivals() throws Exception {
        Path party = Path.of(getClass().getResource("/campaigns/party/campaign.json").toURI()).getParent();
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", dir.resolve("saves.db").toString(), "--seed", "4", "--campaign", party.toString()}));
        AdminConsole console = new AdminConsole(dominion.server(), InputStream.nullInputStream(),
                new PrintStream(printed, true, StandardCharsets.UTF_8), () -> { }).withStory(dominion.story());

        String field = dump(console);
        assertTrue(field.contains("    1  ally Kestrel\n"), field);
        assertTrue(field.contains("    1  ally Wren\n"), field);
        assertTrue(field.contains("  wild Gnawer\n"), field);
        assertFalse(field.contains("?"), "no unit is anyone unknown: " + field);

        runOnLoop(() -> dominion.story().jumpTo(2));
        String race = dump(console);
        assertTrue(race.contains("    3  The Grey Lances Grey Lance\n"), race);
        assertTrue(race.contains("    3  The Red Hounds Red Hound\n"), race);

        // A rival team the chapter doesn't list, as only a test can make, goes by its number.
        runOnLoop(() -> dominion.engine().spawn(UnitType.valueOf("PARTY_LANCE"), Unit.rivalOwner(4), new Position(28, 2),
                Unit.Stance.RIVAL, null));
        String stray = dump(console);
        assertTrue(stray.contains("    1  rival team 4 Grey Lance\n"), stray);
    }

    /** What one {@code dump} prints, once it has printed all of it. */
    private String dump(AdminConsole console) throws Exception {
        printed.reset();
        console.handle("dump");
        long until = System.currentTimeMillis() + 8_000;
        while (!printed.toString(StandardCharsets.UTF_8).contains("Corpses: ")) {
            if (System.currentTimeMillis() > until) throw new AssertionError("no dump: " + printed);
            Thread.sleep(10);
        }
        return printed.toString(StandardCharsets.UTF_8).replace(System.lineSeparator(), "\n");
    }

    private void runOnLoop(Runnable work) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        dominion.server().runOnLoop(() -> {
            try {
                work.run();
                done.complete(null);
            } catch (RuntimeException e) {
                done.completeExceptionally(e);
            }
        });
        done.get(8, TimeUnit.SECONDS);
    }
}
