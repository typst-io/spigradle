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

package io.typst.minecraftmcp.server;

import io.typst.minecraftmcp.server.GameOffException.Reason;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

/**
 * The server or the client, called over HTTP. See {@code mcp-bridge/README.md} for the protocol.
 */
final class Game {
    static final JsonMapper JSON = JsonMapper.shared();

    private static final int CANCEL_TIMEOUT_MS = 5000;
    private static final HttpClient HTTP;

    static {
        // the HTTP server of the JDK closes idle connections after 30 s, and a POST that meets it isn't sent again
        System.setProperty("jdk.httpclient.keepalive.timeout", "10");
        HTTP = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    private final String name;
    private final Path directory;
    private final Path discovery;
    private final GameLog log;

    /**
     * @param name      what the AI knows it as
     * @param directory where it runs
     */
    Game(String name, Path directory) {
        this.name = name;
        this.directory = directory;
        this.discovery = directory.resolve("minecraft-mcp.json");
        this.log = new GameLog(directory.resolve("logs/latest.log"));
    }

    Path directory() {
        return directory;
    }

    GameLog log() {
        return log;
    }

    /**
     * @param timeoutMs has to be longer than what the method itself may take
     * @throws GameOffException if the game doesn't answer
     * @throws ToolException    if it answers with an error
     */
    JsonNode call(String method, ObjectNode params, long timeoutMs) throws ToolException, InterruptedException {
        return call(findAgent(), method, params, timeoutMs);
    }

    /**
     * Calls {@code java.execute}, and cancels it in the game if this thread is interrupted: the game doesn't notice that
     * nobody waits for its answer anymore.
     */
    JsonNode executeJava(ObjectNode params, long timeoutMs) throws ToolException, InterruptedException {
        JsonNode agent = findAgent();
        String id = UUID.randomUUID().toString();
        try {
            return call(agent, "java.execute", params.put("id", id), timeoutMs);
        } catch (InterruptedException e) {
            // Not send(), which another interrupt would end. Nobody is there to be told if it fails.
            HTTP.sendAsync(request(agent, "java.cancel", JSON.createObjectNode().put("id", id), CANCEL_TIMEOUT_MS),
                    HttpResponse.BodyHandlers.discarding());
            throw e;
        }
    }

    private static HttpRequest request(JsonNode agent, String method, ObjectNode params, long timeoutMs) {
        ObjectNode body = JSON.createObjectNode().put("method", method);
        body.set("params", params);
        return HttpRequest.newBuilder(URI.create(agent.path("url").asString("") + "/rpc"))
                .header("Authorization", "Bearer " + agent.path("token").asString(""))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofMillis(timeoutMs))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
    }

    private JsonNode call(JsonNode agent, String method, ObjectNode params, long timeoutMs)
            throws ToolException, InterruptedException {
        HttpRequest request = request(agent, method, params, timeoutMs);
        JsonNode answer;
        try {
            answer = JSON.readTree(HTTP.send(request, HttpResponse.BodyHandlers.ofString()).body());
        } catch (ConnectException | HttpConnectTimeoutException e) {
            throw off(Reason.NOT_RUNNING, "doesn't accept connections, so it's probably stopping.");
        } catch (HttpTimeoutException e) {
            throw off(Reason.NO_ANSWER, "didn't answer `" + method + "` in " + timeoutMs
                    + " ms. Its main thread may be blocked: see `logs`.");
        } catch (IOException e) {
            throw off(Reason.LOST, "went away during `" + method + "`: it has stopped, or its plugins were reloaded. "
                    + "Check `status` before you start it again.");
        } catch (JacksonException e) {
            throw new ToolException("The " + name + " gave a broken answer to `" + method + "`: " + e.getOriginalMessage());
        }
        if (answer.has("error")) {
            throw new ToolException(answer.path("error").asString(""));
        }
        return answer.path("result");
    }

    long pid() throws ToolException {
        return findAgent().path("pid").asLong(0);
    }

    /**
     * Reads the file each time, since the game may have been restarted.
     */
    private JsonNode findAgent() throws GameOffException {
        JsonNode agent;
        long writtenAt;
        try {
            agent = JSON.readTree(Files.readAllBytes(discovery));
            writtenAt = Files.getLastModifiedTime(discovery).toMillis();
        } catch (NoSuchFileException e) {
            throw off(Reason.NOT_RUNNING, "isn't running, or is still starting: see `logs`.");
        } catch (IOException | JacksonException e) {
            throw off(Reason.NO_ANSWER, "can't be found, since " + discovery + " can't be read: " + e.getMessage());
        }
        // a killed game leaves its file, and its pid may belong to another program by now
        boolean isRunning = ProcessHandle.of(agent.path("pid").asLong(0))
                .flatMap(process -> process.info().startInstant())
                .map(startedAt -> startedAt.toEpochMilli() <= writtenAt)
                .orElse(false);
        if (!isRunning) {
            throw off(Reason.NOT_RUNNING, "was killed or has crashed: see `logs`.");
        }
        return agent;
    }

    private GameOffException off(Reason reason, String message) {
        return new GameOffException(reason, "The " + name + " " + message);
    }
}
