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

package io.typst.minecraftmcp.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The HTTP server in a game that the MCP server calls. See README.md of this module for the protocol.
 *
 * <p>It only listens on the loopback address, and refuses the calls without the token, which only those who can read
 * the {@code discovery} file know.
 */
public final class BridgeServer implements AutoCloseable {
    /**
     * The file that the MCP server looks for in the directory of a game.
     */
    public static final String FILE_NAME = "minecraft-mcp.json";

    private static final int MAX_BODY_BYTES = 4 * 1024 * 1024;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final HttpServer server;
    private final ExecutorService executor;
    private final Path discovery;
    private final String token;
    private final Map<String, RpcHandler> handlers;

    private BridgeServer(HttpServer server, ExecutorService executor, Path discovery, String token,
                         Map<String, RpcHandler> handlers) {
        this.server = server;
        this.executor = executor;
        this.discovery = discovery;
        this.token = token;
        this.handlers = handlers;
    }

    /**
     * Starts the server, and writes its address and token to {@code discovery}.
     */
    public static BridgeServer start(Path discovery, Map<String, RpcHandler> handlers) throws IOException {
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        String token = HexFormat.of().formatHex(secret);
        HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        ExecutorService executor = Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "minecraft-mcp");
            thread.setDaemon(true);
            return thread;
        });
        BridgeServer server = new BridgeServer(http, executor, discovery, token, Map.copyOf(handlers));
        http.setExecutor(executor);
        http.createContext("/rpc", server::respond);
        http.start();
        try {
            server.writeDiscovery();
        } catch (IOException e) {
            server.close();
            throw e;
        }
        return server;
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void writeDiscovery() throws IOException {
        JsonObject json = new JsonObject();
        json.addProperty("url", url());
        json.addProperty("token", token);
        json.addProperty("pid", ProcessHandle.current().pid());
        Files.createDirectories(discovery.getParent());
        // a reader never sees a half-written file
        Path temp = Files.createTempFile(discovery.getParent(), discovery.getFileName().toString(), ".tmp");
        if (temp.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-------"));
        }
        Files.writeString(temp, GSON.toJson(json));
        try {
            Files.move(temp, discovery, StandardCopyOption.ATOMIC_MOVE);
        } catch (FileSystemException e) {
            // it isn't supported, or Windows refuses it while the old file is being read. This deletes the old one first,
            // so a reader may miss it for a moment
            Files.move(temp, discovery, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!isAuthorized(exchange.getRequestHeaders().getFirst("Authorization"))) {
                send(exchange, 401, error("Unauthorized"));
                return;
            }
            if (!exchange.getRequestMethod().equals("POST")) {
                send(exchange, 405, error("Only POST is allowed"));
                return;
            }
            byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
            if (body.length > MAX_BODY_BYTES) {
                send(exchange, 413, error("The request is too big"));
                return;
            }
            send(exchange, 200, call(new String(body, StandardCharsets.UTF_8)));
        }
    }

    private boolean isAuthorized(String header) {
        return header != null && MessageDigest.isEqual(
                header.getBytes(StandardCharsets.UTF_8), ("Bearer " + token).getBytes(StandardCharsets.UTF_8));
    }

    private JsonObject call(String body) {
        try {
            JsonObject request = JsonParser.parseString(body).getAsJsonObject();
            String method = request.get("method").getAsString();
            RpcHandler handler = handlers.get(method);
            if (handler == null) {
                return error("Unknown method: " + method);
            }
            JsonObject params = request.has("params") ? request.getAsJsonObject("params") : new JsonObject();
            JsonObject response = new JsonObject();
            Object result = handler.handle(new Params(params));
            // Gson would leave out the nulls
            response.add("result", result instanceof JsonElement json ? json : GSON.toJsonTree(result));
            return response;
        } catch (RpcException e) {
            return error(e.getMessage());
        } catch (JsonParseException | IllegalStateException | ClassCastException | NumberFormatException e) {
            return error("Bad request: " + e);
        } catch (Throwable e) {
            // the code of a user can throw anything, and the caller has to know it
            return error(e.toString());
        }
    }

    private static JsonObject error(String message) {
        JsonObject response = new JsonObject();
        response.addProperty("error", message);
        return response;
    }

    private static void send(HttpExchange exchange, int status, JsonObject response) throws IOException {
        byte[] bytes = response.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
        try {
            // another game may have replaced it
            if (Files.exists(discovery) && Files.readString(discovery).contains(token)) {
                Files.delete(discovery);
            }
        } catch (IOException ignored) {
            // the readers check the pid
        }
    }
}
