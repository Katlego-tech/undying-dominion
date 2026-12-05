package com.undyingdominion;

import com.undyingdominion.net.Beacon;

import java.nio.file.Path;

/** Command line options, parsed the Robot Worlds way: every flag optional, unknown flags rejected. */
public class ServerOptions {

    public static final int DEFAULT_PORT = 5000;
    public static final int DEFAULT_MAX_PLAYERS = 8;
    public static final String DEFAULT_MAP = "classpath:/maps/default.properties";
    public static final String DEFAULT_DB = "undying-dominion.db";
    public static final int DEFAULT_GRACE_SECONDS = 30;
    public static final int DEFAULT_HUB_MATCH_MINUTES = 10;
    public static final String DEFAULT_LOG_DIR = "logs";

    private int port = DEFAULT_PORT;
    private int maxPlayers = DEFAULT_MAX_PLAYERS;
    private String mapLocation = DEFAULT_MAP;
    private Long seed;
    private boolean wildCreatures = true;
    private boolean dashboard = true;
    private String campaignFolder;
    private String database = DEFAULT_DB;
    private String resume;
    private int graceSeconds = DEFAULT_GRACE_SECONDS;
    private boolean mapGiven;
    private boolean beacon = true;
    private String hubCampaignFolder;
    private int maxCampaigns = 4;
    private int beaconPort = Beacon.DEFAULT_PORT;
    private int matchMinutes;
    private int hubMatchMinutes = DEFAULT_HUB_MATCH_MINUTES;
    private boolean hubMatchMinutesGiven;
    private String logDir = DEFAULT_LOG_DIR;
    private int teams = 1;
    private boolean teamsGiven;

    /** Options built in code rather than read from the command line. */
    public static ServerOptions of(int port, int maxPlayers, String mapLocation, Long seed, boolean wildCreatures) {
        ServerOptions options = new ServerOptions();
        options.port = port;
        options.maxPlayers = maxPlayers;
        options.mapLocation = mapLocation;
        options.seed = seed;
        options.wildCreatures = wildCreatures;
        return options;
    }

    public static ServerOptions parse(String[] args) {
        ServerOptions options = new ServerOptions();
        if (args == null) return options;

        for (int i = 0; i < args.length; i++) {
            String flag = args[i];
            switch (flag) {
                case "-p", "--port" -> options.port = range(value(args, ++i, flag), flag, 0, 65535);
                case "-mc", "--max-clients" -> options.maxPlayers = range(value(args, ++i, flag), flag, 1, 64);
                case "-m", "--map" -> {
                    options.mapLocation = value(args, ++i, flag);
                    options.mapGiven = true;
                }
                case "--seed" -> options.seed = parseLong(value(args, ++i, flag), flag);
                case "--no-wild" -> options.wildCreatures = false;
                case "--plain" -> options.dashboard = false;
                case "--campaign" -> options.campaignFolder = value(args, ++i, flag);
                case "--db" -> options.database = value(args, ++i, flag);
                case "--resume" -> options.resume = value(args, ++i, flag);
                case "--grace" -> options.graceSeconds = grace(value(args, ++i, flag));
                case "--no-beacon" -> options.beacon = false;
                case "--campaign-folder" -> options.hubCampaignFolder = value(args, ++i, flag);
                case "--max-campaigns" -> options.maxCampaigns = range(value(args, ++i, flag), flag, 0, 32);
                case "--beacon-port" -> options.beaconPort = range(value(args, ++i, flag), flag, 1, 65535);
                case "--match" -> options.matchMinutes = matchMinutes(value(args, ++i, flag));
                case "--match-minutes" -> {
                    options.hubMatchMinutes = hubMatchMinutes(value(args, ++i, flag));
                    options.hubMatchMinutesGiven = true;
                }
                case "--log-dir" -> options.logDir = value(args, ++i, flag);
                case "--teams" -> {
                    options.teams = teams(value(args, ++i, flag));
                    options.teamsGiven = true;
                }
                default -> throw new IllegalArgumentException("Unknown option: " + flag);
            }
        }
        if (options.hubMatchMinutesGiven && !options.hub()) {
            throw new IllegalArgumentException("--match-minutes is for a plain start, which runs every mode");
        }
        if (options.teamsGiven && options.matchMinutes == 0) {
            throw new IllegalArgumentException("--teams needs --match");
        }
        if (options.matchMinutes > 0 && (options.campaignFolder != null || options.resume != null)) {
            throw new IllegalArgumentException("--match plays on a map; drop --campaign and --resume");
        }
        if (options.resume != null && (options.campaignFolder != null || options.mapGiven)) {
            throw new IllegalArgumentException("--resume takes its world from the save; drop --campaign and --map");
        }
        return options;
    }

    private static String value(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for option: " + flag);
        }
        return args[index];
    }

    private static int range(String raw, String flag, int min, int max) {
        int parsed;
        try {
            parsed = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(flag + " must be an integer, got: " + raw);
        }
        if (parsed < min || parsed > max) {
            throw new IllegalArgumentException(flag + " must be " + min + ".." + max + ", got " + parsed);
        }
        return parsed;
    }

    private static int grace(String raw) {
        try {
            int seconds = Integer.parseInt(raw);
            if (seconds >= 0 && seconds <= 3600) return seconds;
        } catch (NumberFormatException e) {
            // refused below, like a value out of range
        }
        throw new IllegalArgumentException("--grace takes 0 to 3600 seconds");
    }

    private static int matchMinutes(String raw) {
        try {
            int minutes = Integer.parseInt(raw);
            if (minutes >= 1 && minutes <= 60) return minutes;
        } catch (NumberFormatException e) {
            // refused below, like a value out of range
        }
        throw new IllegalArgumentException("--match takes 1 to 60 minutes");
    }

    private static int teams(String raw) {
        try {
            int size = Integer.parseInt(raw);
            if (size >= 1 && size <= 4) return size;
        } catch (NumberFormatException e) {
            // refused below, like a value out of range
        }
        throw new IllegalArgumentException("--teams takes 1 to 4");
    }

    private static int hubMatchMinutes(String raw) {
        try {
            int minutes = Integer.parseInt(raw);
            if (minutes >= 0 && minutes <= 60) return minutes;
        } catch (NumberFormatException e) {
            // refused below, like a value out of range
        }
        throw new IllegalArgumentException("--match-minutes takes 0 to 60 minutes");
    }

    private static long parseLong(String raw, String flag) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(flag + " must be an integer, got: " + raw);
        }
    }

    public int port()             { return port; }
    public int maxPlayers()       { return maxPlayers; }
    public String mapLocation()   { return mapLocation; }
    public Long seed()            { return seed; }
    public boolean wildCreatures(){ return wildCreatures; }
    /** A folder holding campaign.json, to play its story instead of a free-for-all. Null if none. */
    public String campaignFolder() { return campaignFolder; }
    /** The name of a saved game to carry on from instead of starting a fresh world. Null if none. */
    public String resume()        { return resume; }
    /** The SQLite file saves are kept in. Relative paths are from the working directory. */
    public String database()      { return database; }
    /** How long a dropped player's place is kept for them to rejoin. Zero removes them on drop. */
    public int graceSeconds()     { return graceSeconds; }
    /** Whether to run the full-screen terminal dashboard. Ignored when there is no interactive terminal. */
    public boolean dashboard()    { return dashboard; }
    /** Whether the Dominion announces itself on the LAN for the Android app (docs/design/android.md). */
    public boolean beacon()       { return beacon; }
    public int beaconPort()       { return beaconPort; }
    /** The length of each match with {@code --match}, 1 to 60 minutes; 0 when this Dominion runs no matches. */
    public int matchMinutes()     { return matchMinutes; }
    /** The team size with {@code --teams}, 1 to 4 (docs/design/teams.md §6); 1, no teams, by default. */
    public int teams()            { return teams; }
    /**
     * The length of the hub's matches with {@code --match-minutes}, 1 to 60 (10 by default); 0 when the
     * hub runs no match world, and on a single-mode server (docs/design/modes.md §11.2).
     */
    public int hubMatchMinutes()  { return hub() ? hubMatchMinutes : 0; }
    /**
     * A plain start is a hub, every mode at once (docs/design/modes.md); a campaign, a resume, a map
     * of the host's own or {@code --match} gives a single-mode server, as before.
     */
    public boolean hub()          { return campaignFolder == null && resume == null && !mapGiven && matchMinutes == 0; }
    /** Where a hub reads its campaign: --campaign-folder, else story/arc1 beside the server or one level up. */
    public Path hubCampaignFolder() {
        if (hubCampaignFolder != null) return Path.of(hubCampaignFolder);
        for (String candidate : new String[] {"story/arc1", "../story/arc1"}) {
            Path folder = Path.of(candidate);
            if (folder.resolve("campaign.json").toFile().isFile()) return folder;
        }
        return null;
    }
    public int maxCampaigns()     { return maxCampaigns; }
    /**
     * The folder {@code server.log} and {@code client.log} are kept in (docs/design/logging.md), relative to
     * the working directory like the database; null with {@code --log-dir none}, which keeps no files.
     */
    public Path logDir()          { return logDir.equalsIgnoreCase("none") ? null : Path.of(logDir); }
}
