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

package io.typst.minecraftmcp.fabric;

import com.mojang.logging.LogUtils;
import io.typst.minecraftmcp.bridge.BridgeServer;
import io.typst.minecraftmcp.bridge.Params;
import io.typst.minecraftmcp.bridge.RpcException;
import io.typst.minecraftmcp.bridge.RpcHandler;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.player.LocalPlayer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Lets the MCP server call the client while it runs.
 */
public final class McpClient {
    private static BridgeServer server;

    private McpClient() {
    }

    public static void start() {
        Map<String, RpcHandler> handlers = new HashMap<>();
        handlers.put("status", params -> GameThread.call(McpClient::status));
        handlers.put("server.join", McpClient::join);
        handlers.put("screenshot", Screenshots::take);
        handlers.put("gui.read", Screens::read);
        handlers.put("gui.action", Screens::act);
        handlers.put("chat.send", Chat::send);
        handlers.put("chat.read", Chat::read);
        handlers.put("input", Input::handle);
        handlers.put("player.state", PlayerState::read);
        try {
            Path gameDir = FabricLoader.getInstance().getGameDir().toAbsolutePath();
            server = BridgeServer.start(gameDir.resolve(BridgeServer.FILE_NAME), handlers);
        } catch (IOException e) {
            LogUtils.getLogger().error("Couldn't start the bridge for the MCP server", e);
        }
    }

    public static void stop() {
        if (server != null) {
            server.close();
        }
    }

    static LocalPlayer player() throws RpcException {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            throw new RpcException("The player isn't in a world");
        }
        return player;
    }

    private record Status(boolean ready, String minecraftVersion, String username, boolean inWorld, String server,
                          ScreenInfo screen, long chatCursor) {
    }

    private record ScreenInfo(String type, String title) {
    }

    private static Status status() {
        Minecraft client = Minecraft.getInstance();
        Screen screen = Compat.screen();
        ServerData server = client.getCurrentServer();
        return new Status(
                client.isGameLoadFinished(),
                SharedConstants.getCurrentVersion().name(),
                client.getUser().getName(),
                client.player != null,
                server == null ? null : server.ip,
                screen == null ? null : new ScreenInfo(screen.getClass().getSimpleName(), Texts.plain(screen.getTitle())),
                Chat.cursor()
        );
    }

    private static Object join(Params params) throws Exception {
        String address = params.getString("address");
        if (!ServerAddress.isValidAddress(address)) {
            throw new RpcException("Not an address: " + address);
        }
        return GameThread.call(() -> {
            Minecraft client = Minecraft.getInstance();
            Screen screen = Compat.screen();
            if (!client.isGameLoadFinished()) {
                // the title screen would replace the connect screen
                throw new RpcException("The client is still loading");
            }
            if (client.level != null) {
                throw new RpcException("The player is already in a world");
            }
            if (screen instanceof ConnectScreen) {
                throw new RpcException("The client is already connecting");
            }
            if (!(screen instanceof TitleScreen || screen instanceof JoinMultiplayerScreen
                    || screen instanceof DisconnectedScreen)) {
                throw new RpcException(screen.getClass().getSimpleName() + " is open, close it before joining");
            }
            ConnectScreen.startConnecting(new TitleScreen(), client, ServerAddress.parseString(address),
                    new ServerData(address, address, ServerData.Type.OTHER), false, null);
            return Map.of();
        });
    }
}
