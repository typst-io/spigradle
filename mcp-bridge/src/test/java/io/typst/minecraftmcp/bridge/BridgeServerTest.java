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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeServerTest {
    @TempDir
    Path dir;

    private Path discovery;
    private BridgeServer server;
    private JsonObject written;

    @BeforeEach
    void start() throws IOException {
        discovery = dir.resolve("server").resolve(BridgeServer.FILE_NAME);
        server = BridgeServer.start(discovery, Map.of(
                "echo", params -> Map.of("text", params.getString("text")),
                "json", Params::json,
                "fail", params -> {
                    throw new LinkageError("broken");
                }
        ));
        written = JsonParser.parseString(Files.readString(discovery)).getAsJsonObject();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private HttpResponse<String> post(String token, String body) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(written.get("url").getAsString() + "/rpc"))
                        .header("Authorization", "Bearer " + token)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
    }

    private String call(String body) throws Exception {
        return post(written.get("token").getAsString(), body).body();
    }

    @Test
    void callsAreAnswered() throws Exception {
        assertEquals("{\"result\":{\"text\":\"<한글>\"}}",
                call("{\"method\":\"echo\",\"params\":{\"text\":\"<한글>\"}}"));
    }

    @Test
    void nullsOfJsonAreKept() throws Exception {
        assertEquals("{\"result\":{\"value\":null}}", call("{\"method\":\"json\",\"params\":{\"value\":null}}"));
    }

    @Test
    void failuresAreReported() throws Exception {
        assertEquals("{\"error\":\"Missing parameter: text\"}", call("{\"method\":\"echo\"}"));
        assertEquals("{\"error\":\"java.lang.LinkageError: broken\"}", call("{\"method\":\"fail\"}"));
        assertEquals("{\"error\":\"Unknown method: x\"}", call("{\"method\":\"x\"}"));
        assertTrue(call("not json").startsWith("{\"error\":\"Bad request"));
    }

    @Test
    void callsWithoutTheTokenAreRefused() throws Exception {
        assertEquals(401, post("wrong", "{\"method\":\"echo\"}").statusCode());
    }

    @Test
    void discoveryFileIsRemovedUnlessItsReplaced() throws Exception {
        assertEquals(ProcessHandle.current().pid(), written.get("pid").getAsLong());
        server.close();
        assertFalse(Files.exists(discovery));

        start();
        Files.writeString(discovery, "{}");
        server.close();
        assertTrue(Files.exists(discovery));
    }
}
