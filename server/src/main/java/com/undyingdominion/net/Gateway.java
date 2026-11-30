package com.undyingdominion.net;

import com.undyingdominion.Logs;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.staticfiles.Location;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The one address players connect to (docs/design/modes.md §3): it serves the client and the web
 * API, and routes each socket to a world by its first message: a {@code join} by its mode, a
 * {@code rejoin} by its token. Everything after goes to that world, which does all the rest.
 */
public final class Gateway {

    private static final Logger log = LoggerFactory.getLogger(Gateway.class);
    /** When run from the server directory, serve the client straight from source so edits show on reload. */
    private static final Path DEV_CLIENT = Path.of("src/main/resources/public");

    /** Which world a player belongs in, and what the server offers. */
    public interface Router {
        /** The world a {@code join} asks for. Throws with the message the player sees if there's none. */
        GameServer forJoin(JSONObject join) throws ProtocolException;

        /** Every world running now, for rejoins. */
        List<GameServer> worlds();

        /** The world that answers {@code /api/world}, {@code /roster} and anything sent before a join. */
        GameServer lobby();

        /** What {@code GET /modes} says. */
        JSONObject modes();
    }

    private final Router router;
    private final Map<String, ClientConnection> connections = new ConcurrentHashMap<>();
    private final Map<String, String> addresses = new ConcurrentHashMap<>();
    private final LogThrottle throttle = new LogThrottle();
    private final Map<String, GameServer> routed = new ConcurrentHashMap<>();
    private final ClientLog clientLog = new ClientLog();
    private Javalin app;

    public Gateway(Router router) {
        this.router = router;
    }

    /** A server with one world: every socket goes to it, as before there were several. */
    static Gateway single(GameServer world) {
        return new Gateway(new Router() {
            @Override public GameServer forJoin(JSONObject join) { return world; }
            @Override public List<GameServer> worlds()            { return List.of(world); }
            @Override public GameServer lobby()                   { return world; }
            @Override public JSONObject modes() {
                return new JSONObject().put("modes", new JSONArray().put(world.modeEntry()));
            }
        });
    }

    public void start(int port) {
        app = Javalin.create(config -> {
            config.startup.showJavalinBanner = false;
            if (Files.isDirectory(DEV_CLIENT)) {
                config.staticFiles.add(DEV_CLIENT.toAbsolutePath().toString(), Location.EXTERNAL);
            } else {
                config.staticFiles.add("/public", Location.CLASSPATH);
            }

            config.routes.ws("/ws", ws -> {
                ws.onConnect(ctx -> {
                    connections.put(ctx.sessionId(), new ClientConnection(ctx));
                    String from = address(ctx.session.getRemoteSocketAddress());
                    addresses.put(ctx.sessionId(), from);
                    if (throttle.allow(from, log)) log.info("Connection {} opened from {}", ctx.sessionId(), from);
                });
                ws.onMessage(ctx -> onMessage(ctx.sessionId(), ctx.message()));
                ws.onClose(ctx -> onClose(ctx.sessionId(), String.valueOf(ctx.status())));
                ws.onError(ctx -> onClose(ctx.sessionId(), "error"));
            });

            // Robot Worlds' Web API iteration asked for GET /world: the world's layout as JSON.
            // Unit positions are left out so the API cannot be used to see through the fog.
            config.routes.get("/api/world", ctx -> ctx.contentType("application/json").result(router.lobby().worldJson()));
            // The join form shows the kits before there's a socket (docs/design/characters.md §6 Client).
            config.routes.get("/roster", ctx -> ctx.contentType("application/json").result(router.lobby().rosterJson()));
            // The title screen's choices (docs/design/modes.md §6).
            config.routes.get("/modes", ctx -> ctx.contentType("application/json").result(router.modes().toString()));
            // What players' browsers saw, kept in client.log (docs/design/logging.md §6).
            config.routes.post("/log", this::clientLog);
        });
        app.start(port);
    }

    public int port() {
        return app.port();
    }

    public void stop() {
        if (app == null) return;
        try {
            app.stop();
        } catch (RuntimeException e) {
            log.warn("Server did not stop cleanly: {}", e.getMessage());
        }
    }

    /** {@code POST /log}: the size is checked before the body is read, and the rest by {@link ClientLog}. */
    private void clientLog(Context ctx) throws IOException {
        if (ctx.contentLength() > ClientLog.MAX_BYTES) {
            ctx.status(ClientLog.TOO_LARGE);
            return;
        }
        byte[] body;
        try (InputStream in = ctx.bodyInputStream()) {
            body = in.readNBytes(ClientLog.MAX_BYTES + 1);
        }
        int answer = body.length > ClientLog.MAX_BYTES
                ? ClientLog.TOO_LARGE
                : clientLog.accept(ctx.ip(), new String(body, StandardCharsets.UTF_8));
        ctx.status(answer);
    }

    /** The host part of a socket's address, for the connection lines. */
    private static String address(SocketAddress address) {
        if (address instanceof InetSocketAddress inet && inet.getAddress() != null) return inet.getAddress().getHostAddress();
        return String.valueOf(address);
    }

    private void onMessage(String sessionId, String raw) {
        ClientConnection connection = connections.get(sessionId);
        if (connection == null) return;
        GameServer world = routed.get(sessionId);
        try {
            route(connection, world, raw);
        } finally {
            Logs.world(null);
        }
    }

    /** Hands a message to its socket's world, choosing one first until the player has a seat; the line it logs names it. */
    private void route(ClientConnection connection, GameServer world, String raw) {
        String sessionId = connection.id();
        // Until a player has a seat, each join or rejoin picks its world afresh, so a refused join can try another.
        if (world == null || connection.getPlayerId() == null) {
            GameServer chosen;
            try {
                chosen = route(raw);
            } catch (ProtocolException e) {
                GameServer.refused(connection, "join", e.getMessage());
                connection.send(SnapshotWriter.error(e.getMessage()));
                return;
            }
            if (chosen != world) {
                if (world != null) world.detach(connection);
                chosen.attach(connection);
                routed.put(sessionId, chosen);
                world = chosen;
            }
        }
        Logs.world(world.mode());
        world.onMessage(connection, raw);
    }

    /** The world a socket's message belongs in: a join's mode, a rejoin's token, else the lobby, which answers it. */
    private GameServer route(String raw) throws ProtocolException {
        JSONObject message;
        String command;
        try {
            message = ProtocolParser.read(raw);
            command = ProtocolParser.commandName(message);
        } catch (ProtocolException | JSONException e) {
            return router.lobby();  // the lobby world reads it again and answers as it always has
        }
        if ("join".equals(command)) return router.forJoin(message);
        if ("rejoin".equals(command) && message.opt("token") instanceof String token) {
            for (GameServer world : router.worlds()) {
                if (world.knowsToken(token)) return world;
            }
        }
        return router.lobby();
    }

    private void onClose(String sessionId, String code) {
        ClientConnection connection = connections.remove(sessionId);
        if (connection == null) return;
        GameServer world = routed.remove(sessionId);
        try {
            if (world != null) Logs.world(world.mode());
            String from = addresses.remove(sessionId);
            if (throttle.allow(from == null ? "unknown address" : from, log)) {
                log.info("Connection {} closed ({})", sessionId, code);
            }
            if (world != null) world.onClose(connection);
            else connection.stop();
        } finally {
            Logs.world(null);
        }
    }
}
