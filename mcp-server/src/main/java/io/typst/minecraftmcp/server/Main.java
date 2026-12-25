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

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.modern.server.feature.ToolsFeature;
import io.modelcontextprotocol.modern.server.transport.StdioMcpTransport;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * An MCP server over stdio that controls a Minecraft server and a client.
 */
public final class Main {
    private static final String USAGE = "Usage: java -jar mcp-server.jar --server <the directory that the server runs in> "
            + "--client <the game directory of the client> [--instructions <a file with more instructions for the AI>]";

    private Main() {
    }

    public static void main(String[] args) throws IOException {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            options.put(args[i], args[i + 1]);
        }
        if (args.length % 2 != 0 || !options.keySet().containsAll(Set.of("--server", "--client"))
                || !Set.of("--server", "--client", "--instructions").containsAll(options.keySet())) {
            System.err.println(USAGE);
            System.exit(1);
        }
        Tools tools = new Tools(new Game("server", directory(options.get("--server"))),
                new Game("client", directory(options.get("--client"))));
        // only MCP may write to stdout
        String version = Main.class.getPackage().getImplementationVersion();

        McpServer server = McpServer.builder()
                .serverInfo(Implementation.builder("minecraft-mcp", version).build())
                .instructions(readInstructions(options.get("--instructions")))
                .feature(ToolsFeature.ofSync(tools))
                .build();
        // until the AI tool closes stdin, even during a call
        StdioMcpTransport transport = new StdioMcpTransport(server, McpJsonDefaults.getMapper());
        System.setOut(System.err);
        transport.start().block();
    }

    private static Path directory(String path) {
        return Path.of(path).toAbsolutePath().normalize();
    }

    /**
     * @param more a file with what is specific to the project, e.g. how to start the games, or null
     */
    private static String readInstructions(String more) throws IOException {
        try (InputStream in = Main.class.getResourceAsStream("instructions.md")) {
            String text = new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8).strip();
            return more == null ? text : text + "\n\n" + Files.readString(Path.of(more)).strip();
        }
    }
}
