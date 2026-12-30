/*
 * Copyright (c) 2026 Spigradle contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.typst.scenario;

import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Stream;

/**
 * The games that a scenario plays in.
 */
final class Games {
    private static final Path DEBUG = Path.of(".gradle/spigradle-debug");
    // far behind the text of the file: Windows doesn't let others read what is locked
    private static final long LOCK_POSITION = 1L << 40;

    // how soon a wait ends after the player was lost; the client answers between two frames
    static final long LOOK_MILLIS = 250;
    // how long a respawned player may see the loading screen, and how often to look
    private static final long LOADING_SECONDS = 10;
    private static final long LOADING_LOOK_MILLIS = 10;

    private static Games current;
    // the directories of the ones that this process has found, for the next scenarios
    private static final Set<Path> FOUND = ConcurrentHashMap.newKeySet();

    private final Game server;
    private final Map<String, Client> clients = new LinkedHashMap<>();
    private final List<Game> clientGames = new ArrayList<>();
    // kept, or the garbage collector would end them
    private final List<FileLock> locks = new ArrayList<>();
    private final Map<String, Client> used = new LinkedHashMap<>();
    private Server usedServer;
    private volatile long lookedAt = System.nanoTime();

    /**
     * Another scenario plays in one of the games.
     */
    static final class BusyException extends RuntimeException {
        BusyException(String message) {
            super(message);
        }
    }

    private Games(Path serverDirectory, List<Path> clientDirectories) {
        server = new Game("server", serverDirectory);
        try {
            boolean hasPlugin = server.isRunning();
            if (hasPlugin) {
                lock(server);
                stopWatching(server, "events.unwatch");
            }
            for (Path directory : clientDirectories) {
                Game game = new Game("client", directory);
                if (game.isRunning()) {
                    clientGames.add(game);
                    lock(game);
                    Client client = prepare(game, hasPlugin);
                    clients.put(client.name(), client);
                }
            }
        } catch (Throwable e) {
            unlock();
            throw e;
        }
    }

    /**
     * Finds the games on the first call. All the clients start at the same time, or a client would miss the messages from
     * before its first use.
     */
    static synchronized Games current() {
        if (current == null) {
            current = new Games(serverDirectory(), clientDirectories());
        }
        return current;
    }

    /**
     * Lets other scenarios play in the games.
     */
    static synchronized void leave() {
        if (current != null) {
            current.unlock();
            current = null;
        }
    }

    /**
     * The directories of the games that the scenarios of this process have played in.
     */
    static Set<Path> found() {
        return FOUND;
    }

    private static Path serverDirectory() {
        return Path.of(System.getProperty("scenario.server", DEBUG.resolve("paper").toString()));
    }

    /**
     * Ends a wait that is in vain, now and then while something is waited for.
     *
     * @throws ScenarioException if a player that the scenario has asked for was disconnected, or has to answer the server
     */
    static void requirePlayers() {
        Games games;
        synchronized (Games.class) {
            games = current;
        }
        if (games == null || System.nanoTime() - games.lookedAt < TimeUnit.MILLISECONDS.toNanos(LOOK_MILLIS)) {
            return;
        }
        games.lookedAt = System.nanoTime();
        games.used().forEach(Client::requirePlayer);
    }

    /**
     * Waits for the keys and the views of the players, which nothing has waited for yet.
     */
    static void settlePlayers() {
        Games games;
        synchronized (Games.class) {
            games = current;
        }
        if (games != null) {
            games.used().forEach(Client::settle);
        }
    }

    private static List<Path> clientDirectories() {
        String directories = System.getProperty("scenario.clients");
        if (directories != null) {
            return Stream.of(directories.split(File.pathSeparator)).map(Path::of).toList();
        }
        List<Path> result = new ArrayList<>(List.of(DEBUG.resolve("client")));
        Path more = DEBUG.resolve("clients");
        if (Files.isDirectory(more)) {
            try (Stream<Path> children = Files.list(more)) {
                children.sorted().forEach(result::add);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return result;
    }

    /**
     * Two scenarios at once would click in the menus of each other. The lock also ends with this process, however it ends.
     */
    private void lock(Game game) {
        FOUND.add(game.directory().toAbsolutePath());
        Path file = game.directory().resolve("scenario.lock");
        try {
            FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock;
            try {
                lock = channel.tryLock(LOCK_POSITION, 1, false);
            } catch (OverlappingFileLockException e) {
                lock = null;
            }
            if (lock == null) {
                channel.close();
                throw new BusyException("Another scenario already plays there: " + Files.readString(file).strip()
                        + ". Wait until it ends");
            }
            locks.add(lock);
            channel.truncate(0);
            channel.write(ByteBuffer.wrap((Main.scenarioName() + " (pid " + ProcessHandle.current().pid() + ")")
                    .getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void unlock() {
        for (FileLock lock : locks) {
            try {
                // the lock ends with it
                lock.acquiredBy().close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /**
     * Closes what the last scenario has left open, lets go of the keys, and waits for a dead player to be alive.
     */
    private static Client prepare(Game game, boolean hasPlugin) {
        stopWatching(game, "packets.unwatch");
        JsonObject status = game.call("status", new JsonObject());
        if (status.get("inWorld").getAsBoolean()) {
            JsonObject reset = game.call("reset", new JsonObject());
            boolean isRespawning = reset.has("respawned") && reset.get("respawned").getAsBoolean();
            // what came of it isn't of the new scenario
            status = isRespawning ? awaitRespawn(game, hasPlugin) : game.call("status", new JsonObject());
        }
        return new Client(game, status.get("username").getAsString(), status.get("chatCursor").getAsLong(), hasPlugin);
    }

    /**
     * Waits until the player is alive, and sees the world instead of the loading screen.
     *
     * @return the status then
     */
    private static JsonObject awaitRespawn(Game game, boolean hasPlugin) {
        JsonObject params = new JsonObject();
        params.addProperty("plugin", hasPlugin);
        game.call("sync", params);
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(LOADING_SECONDS);
        JsonObject status = game.call("status", new JsonObject());
        // the scenario tells what is open if it never closes
        while (isLoading(status) && System.nanoTime() - end < 0) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(LOADING_LOOK_MILLIS));
            status = game.call("status", new JsonObject());
        }
        return status;
    }

    private static boolean isLoading(JsonObject status) {
        return status.has("screen") && status.get("screen") instanceof JsonObject screen
                && screen.get("type").getAsString().equals("LevelLoadingScreen");
    }

    /**
     * A scenario that was killed has left it on, and the game would go on recording.
     */
    private static void stopWatching(Game game, String method) {
        try {
            game.call(method, new JsonObject());
        } catch (ScenarioException ignored) {
            // what the scenario needs of the game tells it
        }
    }

    synchronized Client client(String name) {
        Client client = clients.get(name);
        if (client == null) {
            throw new ScenarioException(clients.isEmpty() ? "No client is running"
                    : "No client is named \"" + name + "\". Running: " + String.join(", ", clients.keySet()));
        }
        used.put(name, client);
        return client;
    }

    Server server() {
        if (!server.isRunning()) {
            // it throws why
            server.call("status", new JsonObject());
        }
        if (usedServer == null) {
            usedServer = new Server(server);
        }
        return usedServer;
    }

    /**
     * The clients that the scenario has asked for.
     */
    synchronized List<Client> used() {
        return List.copyOf(used.values());
    }

    Path serverLog() {
        return server.log();
    }

    /**
     * Without the plugin in the server, a client counts the ticks, which is less exact.
     */
    void waitTicks(int count) {
        Game game = server.isRunning() || clientGames.isEmpty() ? server : clientGames.getFirst();
        JsonObject params = new JsonObject();
        params.addProperty("ticks", count);
        game.call("ticks.wait", params);
    }

    /**
     * Lets go of the keys and stops recording, or it would go on until the next scenario.
     */
    void finish() {
        List<Runnable> tasks = new ArrayList<>();
        used.values().forEach(client -> tasks.add(client::finish));
        if (usedServer != null) {
            tasks.add(usedServer::finish);
        }
        for (Runnable task : tasks) {
            try {
                task.run();
            } catch (ScenarioException ignored) {
                // the game is off, or the player isn't there
            }
        }
    }

    void cancelCode() {
        server.cancelCode();
    }
}
