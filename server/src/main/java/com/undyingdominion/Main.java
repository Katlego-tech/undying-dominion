package com.undyingdominion;

import com.undyingdominion.net.AdminConsole;
import com.undyingdominion.tui.ServerTui;

/**
 * Starts a Dominion. In an interactive terminal it runs the full-screen dashboard; with
 * {@code --plain}, or when output is piped or there is no terminal (a container, a service), it
 * runs a plain line-by-line console instead.
 */
public class Main {

    public static void main(String[] args) throws Exception {
        ServerOptions options;
        try {
            options = ServerOptions.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.println("Usage: [-p port] [-m map.properties | --campaign folder | --resume save] [--match minutes [--teams size]] [--match-minutes minutes] [--db saves.db]"
                    + " [-mc max-players] [--grace seconds] [--seed n] [--no-wild] [--log-dir folder|none] [--plain]");
            System.exit(2);
            return;
        }

        // Before the world rises, so every line it writes is kept (docs/design/logging.md).
        Logs.start(options.logDir());
        if (options.dashboard() && System.console() != null) {
            ServerTui.run(options);
            return;
        }

        Dominion dominion;
        try {
            dominion = Dominion.raise(options);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(2);
            return;
        }
        System.out.printf("* Raising the Dominion.. [map: %d x %d, obstacles: %d, max players: %d]%n",
                dominion.map().getWidth(), dominion.map().getHeight(), dominion.map().getObstacles().size(),
                options.maxPlayers());
        if (dominion.story() != null) System.out.println("* Campaign: " + dominion.story().campaign().title());
        if (dominion.match() != null) System.out.println("* Matches of " + minutes(options.matchMinutes())
                + ": players ready up in the lobby, or type start.");
        if (dominion.hub() != null && dominion.hub().matchWorld() != null) System.out.println("* Matches of "
                + minutes(options.hubMatchMinutes()) + " in the match world: players ready up in its lobby, or type start.");
        System.out.println("* Logs: " + (Logs.dir() == null ? "none" : Logs.dir()));
        System.out.printf("* Open http://localhost:%d to play. Type help for console commands.%n", dominion.server().port());

        Runtime.getRuntime().addShutdownHook(new Thread(dominion::close));
        new AdminConsole(dominion.server(), System.in, System.out, () -> System.exit(0))
                .withStory(dominion.story()).withSaves(dominion.saves())
                .withMatchWorld(dominion.hub() == null ? null : dominion.hub().matchWorld()).start();
    }

    private static String minutes(int minutes) {
        return minutes == 1 ? "1 minute" : minutes + " minutes";
    }
}
