package com.undyingdominion.net;

import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.game.Roster;
import com.undyingdominion.world.MapConfig;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * GameServer's match hooks where timing matters (docs/design/matches.md §11 row 11): the join gate
 * is asked again under the seat table's lock, and readiness sent while a join is landing ends as the
 * player last asked.
 */
class MatchHooksTest {

    private static final String CLOSED = "A match is under way. Join when it ends";

    private GameServer server;

    @AfterEach
    void stop() {
        if (server != null) server.stop();
    }

    @Test
    void theJoinGateIsAskedAgainUnderTheSeatLockSoAJoinCannotSlipIntoAMatchThatJustBegan() throws IOException {
        server = new GameServer(engine(), 4);
        server.offerCommanders(Roster.builtIn());
        // Open when first asked, closed from then on: a match that began between the two questions.
        AtomicInteger asked = new AtomicInteger();
        server.setJoinGate(() -> asked.incrementAndGet() == 1 ? null : CLOSED);
        Recorder socket = new Recorder("late");
        server.attach(socket.connection);

        server.onMessage(socket.connection, join("Ilsa"));

        assertEquals(CLOSED, socket.awaitError());
        assertEquals(0, server.joinedCount(), "no seat is taken");
        assertNull(socket.connection.getPlayerId(), "the socket can still join once the match ends");
        assertTrue(asked.get() >= 2, "the gate is asked again under the lock");
    }

    @Test
    void readyThenNotReadyWhileTheJoinLandsEndsNotReady() throws Exception {
        server = new GameServer(engine(), 4);
        server.offerCommanders(Roster.builtIn());
        List<Boolean> applied = Collections.synchronizedList(new ArrayList<>());
        server.setReadyHandler((playerId, ready) -> applied.add(ready));
        Recorder socket = new Recorder("racer");
        server.attach(socket.connection);

        // The join and ready:true arrive after this step's admit, so the ready waits a step for the
        // join; ready:false arrives after them, still before the next step.
        AtomicBoolean sentFirst = new AtomicBoolean();
        CountDownLatch steps = new CountDownLatch(6);
        server.addStepListener(() -> {
            if (sentFirst.compareAndSet(true, false)) server.onMessage(socket.connection, ready(false));
            if (socket.connection.getPlayerId() != null) steps.countDown();
        });
        server.startLoop();
        server.runAfterStep(() -> {
            server.onMessage(socket.connection, join("Vesper"));
            server.onMessage(socket.connection, ready(true));
            sentFirst.set(true);
        });

        assertTrue(steps.await(8, TimeUnit.SECONDS), "the loop kept stepping");
        assertTrue(!applied.isEmpty(), "readiness was applied once the player was in the world");
        assertEquals(false, applied.getLast(), "the last word was not ready: " + applied);
    }

    // ------------------------------------------------------------------ helpers

    private static GameEngine engine() throws IOException {
        return new GameEngine(MapConfig.load("classpath:/maps/arena.properties"),
                GameRules.defaults().maxNeutrals(0).corpses(false), new Random(7));
    }

    private static String join(String name) {
        return new JSONObject().put("command", "join").put("name", name).put("commander", "HEXER").toString();
    }

    private static String ready(boolean ready) {
        return new JSONObject().put("command", "ready").put("ready", ready).toString();
    }

    /** A connection whose transport keeps what it's sent. */
    private static final class Recorder {
        final List<String> sent = Collections.synchronizedList(new ArrayList<>());
        final ClientConnection connection;

        Recorder(String id) {
            connection = new ClientConnection(new ClientConnection.Transport() {
                @Override public String id()                         { return id; }
                @Override public void send(String text)              { sent.add(text); }
                @Override public void close(int code, String reason) { }
            });
        }

        String awaitError() {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (System.nanoTime() < deadline) {
                synchronized (sent) {
                    for (String text : sent) {
                        JSONObject message = new JSONObject(text);
                        if (message.getString("type").equals("error")) return message.getString("message");
                    }
                }
                Thread.onSpinWait();
            }
            return fail("no error was sent: " + sent);
        }
    }
}
