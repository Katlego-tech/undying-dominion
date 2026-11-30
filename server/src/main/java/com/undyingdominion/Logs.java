package com.undyingdominion;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.filter.ThresholdFilter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.rolling.SizeAndTimeBasedRollingPolicy;
import ch.qos.logback.core.util.FileSize;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The logs the host keeps on disk (docs/design/logging.md): {@code server.log} for every server line at
 * INFO and above, {@code client.log} for what players' browsers report, both rolling daily and at 10 MB,
 * kept 14 days and 200 MB in all. The console lines come from {@code logback.xml} and need nothing here.
 *
 * <p>Files are only written once {@link #start} has named a folder, which {@code Main} and the dashboard
 * do; a Dominion raised by a test writes nothing to disk.
 */
public final class Logs {

    /** The logger {@code client.log} is written through; it never reaches the console. */
    public static final String CLIENT = "client";
    /** The MDC key naming the world a line belongs to: {@code free-for-all}, {@code campaign} or {@code match}. */
    public static final String WORLD = "world";

    private static final String TIME = "%d{yyyy-MM-dd'T'HH:mm:ss.SSSXXX}";
    private static final String SERVER_LINE = TIME + " %-5level [%X{" + WORLD + ":--}] %logger{0} - %msg%n";
    private static final String CLIENT_LINE = TIME + " %-5level %msg%n";
    private static final String SERVER_APPENDER = "SERVER_FILE";
    private static final String CLIENT_APPENDER = "CLIENT_FILE";

    private static volatile Path dir;

    private Logs() {
    }

    /**
     * Points the two log files at {@code dir}, creating it, and has every thread that dies of an uncaught
     * exception logged. A null {@code dir} ({@code --log-dir none}) writes no files. Called again, it moves
     * the files; a folder that can't be made costs only the files, with a warning on the console.
     */
    public static synchronized void start(Path dir) {
        Thread.setDefaultUncaughtExceptionHandler((thread, error) ->
                LoggerFactory.getLogger(Logs.class).error("Uncaught on {}", thread.getName(), error));
        stop();
        if (dir == null) return;
        Path absolute = dir.toAbsolutePath().normalize();
        try {
            Files.createDirectories(absolute);
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(Logs.class).warn("No log files: {} could not be made ({})", absolute, e.getMessage());
            return;
        }
        LoggerContext context = context();
        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        root.addAppender(appender(context, SERVER_APPENDER, absolute, "server", SERVER_LINE));
        Logger client = context.getLogger(CLIENT);
        client.setAdditive(false);
        client.addAppender(appender(context, CLIENT_APPENDER, absolute, "client", CLIENT_LINE));
        Logs.dir = absolute;
        LoggerFactory.getLogger(Logs.class).info("Logs: {}", absolute);
    }

    /** Stops writing the files, closing them; the console goes on. Tests use it to let go of a folder. */
    public static synchronized void stop() {
        LoggerContext context = context();
        detach(context.getLogger(Logger.ROOT_LOGGER_NAME), SERVER_APPENDER);
        detach(context.getLogger(CLIENT), CLIENT_APPENDER);
        dir = null;
    }

    /** The folder the files are written to, absolute, or null while none are. */
    public static Path dir() {
        return dir;
    }

    /** Names the world the calling thread's lines belong to, or clears it with null. */
    public static void world(String id) {
        if (id == null) MDC.remove(WORLD);
        else MDC.put(WORLD, id);
    }

    private static LoggerContext context() {
        return (LoggerContext) LoggerFactory.getILoggerFactory();
    }

    private static void detach(Logger logger, String name) {
        var appender = logger.getAppender(name);
        if (appender == null) return;
        logger.detachAppender(appender);
        appender.stop();
    }

    private static RollingFileAppender<ILoggingEvent> appender(LoggerContext context, String name, Path dir, String file,
                                                              String pattern) {
        RollingFileAppender<ILoggingEvent> appender = new RollingFileAppender<>();
        appender.setContext(context);
        appender.setName(name);
        appender.setFile(dir.resolve(file + ".log").toString());

        SizeAndTimeBasedRollingPolicy<ILoggingEvent> rolling = new SizeAndTimeBasedRollingPolicy<>();
        rolling.setContext(context);
        rolling.setParent(appender);
        rolling.setFileNamePattern(dir.resolve(file + ".%d{yyyy-MM-dd}.%i.log").toString());
        rolling.setMaxFileSize(FileSize.valueOf("10MB"));
        rolling.setMaxHistory(14);
        rolling.setTotalSizeCap(FileSize.valueOf("200MB"));
        rolling.start();
        appender.setRollingPolicy(rolling);

        PatternLayoutEncoder encoder = new PatternLayoutEncoder();
        encoder.setContext(context);
        encoder.setPattern(pattern);
        encoder.start();
        appender.setEncoder(encoder);

        ThresholdFilter threshold = new ThresholdFilter();
        threshold.setContext(context);
        threshold.setLevel(Level.INFO.levelStr);
        threshold.start();
        appender.addFilter(threshold);

        appender.start();
        return appender;
    }
}
