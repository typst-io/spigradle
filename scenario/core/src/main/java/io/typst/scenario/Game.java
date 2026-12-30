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
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The server or a client, called over HTTP. See {@code scenario/bridge/README.md} for the protocol.
 */
final class Game {
    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int CANCEL_TIMEOUT_MS = 2000;
    private static final int JAVA_TIMEOUT_MS = 60_000;
    // the games give up earlier
    private static final int READ_TIMEOUT_MS = JAVA_TIMEOUT_MS + 5000;

    static {
        // Java would send a POST again if the connection breaks, and the player would do it twice
        System.setProperty("sun.net.http.retryPost", "false");
    }

    // to all the games
    private static final AtomicLong CALLS = new AtomicLong();
    // the ones that don't look at what the players have done
    private static final Set<String> BLIND_METHODS = Set.of("sync", "status", "keys", "look", "ticks.wait");

    // the only place where a game may be, so the token isn't sent anywhere else
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "[::1]");
    // a file system may round the time of the file down, FAT by 2 seconds
    private static final long MODIFICATION_TIME_ERROR_MS = 2000;

    private final String name;
    private final Path directory;
    // the shutdown hook reads it too
    private volatile JsonObject address;
    // the id of the java.execute that runs, or null
    private volatile String runningCode;

    /**
     * @param name      what the messages call it
     * @param directory where it runs
     */
    Game(String name, Path directory) {
        this.name = name;
        this.directory = directory;
    }

    Path directory() {
        return directory;
    }

    boolean isRunning() {
        try {
            findAddress();
            return true;
        } catch (ScenarioException e) {
            return false;
        }
    }

    /**
     * How often the scenario has called any game.
     */
    static long calls() {
        return CALLS.get();
    }

    /**
     * @param plugin the plugin whose classes come first, or null
     */
    Object executeJava(String code, String plugin) {
        JsonObject params = new JsonObject();
        if (plugin != null) {
            params.addProperty("plugin", plugin);
        }
        String id = UUID.randomUUID().toString();
        params.addProperty("code", code);
        params.addProperty("timeoutMs", JAVA_TIMEOUT_MS);
        params.addProperty("id", id);
        runningCode = id;
        try {
            return Values.ofJson(call("java.execute", params).get("value"));
        } finally {
            runningCode = null;
        }
    }

    /**
     * Stops the code that still runs in the game, which doesn't notice that nobody waits for it anymore.
     */
    void cancelCode() {
        String id = runningCode;
        if (id != null) {
            JsonObject params = new JsonObject();
            params.addProperty("id", id);
            try {
                send(address, "java.cancel", params, CANCEL_TIMEOUT_MS);
            } catch (IOException | RuntimeException ignored) {
                // the game is off, or a client, which can't cancel
            }
        }
    }

    /**
     * @throws ScenarioException if the game doesn't answer, or answers with an error
     */
    JsonObject call(String method, JsonObject params) {
        if (!BLIND_METHODS.contains(method)) {
            Games.settlePlayers();
        }
        CALLS.incrementAndGet();
        if (address == null) {
            address = findAddress();
        }
        JsonObject answer;
        try {
            try {
                answer = send(address, method, params, READ_TIMEOUT_MS);
            } catch (ConnectException e) {
                // it wasn't sent, and the game may have been restarted
                address = findAddress();
                answer = send(address, method, params, READ_TIMEOUT_MS);
            }
        } catch (ConnectException e) {
            throw new ScenarioException("The " + name + " doesn't accept connections, so it's probably stopping", e);
        } catch (SocketTimeoutException e) {
            throw new ScenarioException("The " + name + " didn't answer " + method + " in " + READ_TIMEOUT_MS / 1000
                    + " s. Its main thread may be blocked: see its log", e);
        } catch (IOException | JsonParseException | IllegalStateException e) {
            throw new ScenarioException("The " + name + " went away during " + method + ": " + e, e);
        }
        if (answer.has("error")) {
            throw new ScenarioException(answer.get("error").getAsString());
        }
        return answer.getAsJsonObject("result");
    }

    private static JsonObject send(JsonObject address, String method, JsonObject params, int timeoutMs) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("method", method);
        body.add("params", params);
        // the HttpClient of Java takes half a second more to load
        HttpURLConnection http = (HttpURLConnection) URI.create(address.get("url").getAsString() + "/rpc").toURL()
                .openConnection(Proxy.NO_PROXY);
        http.setRequestProperty("Authorization", "Bearer " + address.get("token").getAsString());
        http.setRequestProperty("Content-Type", "application/json");
        http.setConnectTimeout(CONNECT_TIMEOUT_MS);
        http.setReadTimeout(timeoutMs);
        http.setDoOutput(true);
        try (OutputStream out = http.getOutputStream()) {
            out.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        try (var in = http.getInputStream()) {
            return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private JsonObject findAddress() {
        Path file = directory.resolve("scenario.json");
        try {
            JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            long writtenAt = Files.getLastModifiedTime(file).toMillis();
            // a killed game leaves its file, and its pid may belong to another program by now
            boolean isRunning = ProcessHandle.of(json.get("pid").getAsLong())
                    .flatMap(process -> process.info().startInstant())
                    .map(startedAt -> startedAt.toEpochMilli() <= writtenAt + MODIFICATION_TIME_ERROR_MS)
                    .orElse(false);
            if (isRunning) {
                String url = json.get("url").getAsString();
                if (!LOOPBACK_HOSTS.contains(URI.create(url).getHost())) {
                    throw new ScenarioException("The " + name + " isn't on this computer: " + file + " has " + url);
                }
                return json;
            }
            throw new ScenarioException("The " + name + " was killed or has crashed: see " + log());
        } catch (NoSuchFileException e) {
            throw new ScenarioException("The " + name + " isn't running, or is still starting: see " + log(), e);
        } catch (IOException | JsonParseException e) {
            throw new ScenarioException("The " + name + " can't be found, since " + file + " can't be read: " + e, e);
        }
    }

    Path log() {
        return directory.resolve("logs").resolve("latest.log");
    }
}
