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

package io.typst.minecraftmcp.paper;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import io.typst.minecraftmcp.bridge.BridgeServer;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.TimeUnit;

/**
 * Calls the mod in the client, like the MCP server does.
 *
 * <p>It speaks HTTP by itself, over one connection: a snippet makes hundreds of calls while the main thread waits, and the
 * HTTP clients of Java take ten times as long for each.
 */
final class ClientConnection implements AutoCloseable {
    private static final int CONNECT_TIMEOUT_MS = 3000;
    // the client itself gives up after 10 s
    private static final int READ_TIMEOUT_MS = 15_000;
    // the client closes an idle connection after 30 s, and nobody could tell whether a call on it was still handled
    private static final long MAX_IDLE_NANOS = TimeUnit.SECONDS.toNanos(20);

    private final Path directory;
    private Socket socket;
    private InputStream input;
    private String token;
    private FileTime foundAt;
    private long usedAt;

    /**
     * @param directory where the client runs, or null if the caller hasn't told it
     */
    ClientConnection(Path directory) {
        this.directory = directory;
    }

    /**
     * @throws IllegalStateException if the client doesn't answer, or answers with an error
     */
    synchronized JsonObject call(String method, JsonObject params) {
        JsonObject body = new JsonObject();
        body.addProperty("method", method);
        body.add("params", params);
        JsonObject answer;
        try {
            if (socket == null || System.nanoTime() - usedAt > MAX_IDLE_NANOS || !foundAt.equals(modifiedAt())) {
                connect();
            }
            send(body.toString().getBytes(StandardCharsets.UTF_8));
            answer = JsonParser.parseString(new String(receive(), StandardCharsets.UTF_8)).getAsJsonObject();
            usedAt = System.nanoTime();
        } catch (ConnectException e) {
            close();
            throw new IllegalStateException("The client doesn't accept connections, so it's probably stopping");
        } catch (SocketTimeoutException e) {
            close();
            throw new IllegalStateException("The client didn't answer " + method + " in " + READ_TIMEOUT_MS + " ms");
        } catch (IOException | JsonParseException | NumberFormatException e) {
            close();
            throw new IllegalStateException("The client went away during " + method + ": " + e);
        }
        if (answer.has("error")) {
            throw new IllegalStateException(answer.get("error").getAsString());
        }
        return answer.getAsJsonObject("result");
    }

    /**
     * When the client has written where it is, or null if it's off: it may restart while the snippet runs.
     */
    private FileTime modifiedAt() {
        try {
            return Files.getLastModifiedTime(directory.resolve(BridgeServer.FILE_NAME));
        } catch (IOException e) {
            return null;
        }
    }

    private void connect() throws IOException {
        close();
        JsonObject game = findGame();
        URI url = URI.create(game.get("url").getAsString());
        token = game.get("token").getAsString();
        socket = new Socket();
        socket.setTcpNoDelay(true);
        socket.setSoTimeout(READ_TIMEOUT_MS);
        socket.connect(new InetSocketAddress(url.getHost(), url.getPort()), CONNECT_TIMEOUT_MS);
        input = new BufferedInputStream(socket.getInputStream());
    }

    private void send(byte[] body) throws IOException {
        ByteArrayOutputStream request = new ByteArrayOutputStream();
        request.writeBytes(("POST /rpc HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer " + token
                + "\r\nContent-Type: application/json\r\nContent-Length: " + body.length + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        request.writeBytes(body);
        request.writeTo(socket.getOutputStream());
    }

    /**
     * The body of an answer of {@link BridgeServer}, which always tells its length.
     */
    private byte[] receive() throws IOException {
        int length = 0;
        for (String header = readLine(); !header.isEmpty(); header = readLine()) {
            int colon = header.indexOf(':');
            if (colon > 0 && header.substring(0, colon).equalsIgnoreCase("Content-Length")) {
                length = Integer.parseInt(header.substring(colon + 1).strip());
            }
        }
        byte[] body = input.readNBytes(length);
        if (body.length < length) {
            throw new EOFException("the connection was closed");
        }
        return body;
    }

    private String readLine() throws IOException {
        StringBuilder line = new StringBuilder();
        for (int c = input.read(); c != '\n'; c = input.read()) {
            if (c < 0) {
                throw new EOFException("the connection was closed");
            }
            line.append((char) c);
        }
        return line.toString().stripTrailing();
    }

    private JsonObject findGame() {
        if (directory == null) {
            throw new IllegalStateException("The MCP server hasn't told where the client runs, so it's too old");
        }
        Path discovery = directory.resolve(BridgeServer.FILE_NAME);
        try {
            JsonObject game = JsonParser.parseString(Files.readString(discovery)).getAsJsonObject();
            foundAt = Files.getLastModifiedTime(discovery);
            // a killed game leaves its file, and its pid may belong to another program by now
            boolean isRunning = ProcessHandle.of(game.get("pid").getAsLong())
                    .flatMap(process -> process.info().startInstant())
                    .map(startedAt -> startedAt.toEpochMilli() <= foundAt.toMillis())
                    .orElse(false);
            if (!isRunning) {
                throw new IllegalStateException("The client was killed or has crashed");
            }
            return game;
        } catch (NoSuchFileException e) {
            throw new IllegalStateException("The client isn't running, or is still starting");
        } catch (IOException | JsonParseException e) {
            throw new IllegalStateException("The client can't be found, since " + discovery + " can't be read: " + e);
        }
    }

    @Override
    public synchronized void close() {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // it's of no use anymore
            }
            socket = null;
        }
    }
}
