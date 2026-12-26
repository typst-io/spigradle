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

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerKickEvent;

import java.net.InetSocketAddress;
import java.util.Set;

/**
 * Keeps the player on this machine online when the server kicks them for spamming or flying: an AI sends commands faster
 * than a person, and a test may leave the player in the air.
 *
 * <p>The packet limiter of Paper still applies. It closes the connection without an event.
 */
final class KickGuard implements Listener {
    // Not the cause of the event: a plugin can also kick with it, and that has to work like without this plugin.
    private static final Set<String> REASONS = Set.of("disconnect.spam", "multiplayer.disconnect.flying");

    // before the other listeners, so that they see that it's cancelled
    @EventHandler(priority = EventPriority.LOWEST)
    public void onKick(PlayerKickEvent event) {
        if (isByServer(event.reason()) && isLocal(event.getPlayer().getAddress(), Bukkit.getIp())) {
            event.setCancelled(true);
        }
    }

    static boolean isByServer(Component reason) {
        return reason instanceof TranslatableComponent text && REASONS.contains(text.key());
    }

    /**
     * @param serverIp the {@code server-ip}: if it's set, a client on this machine comes from it, not from localhost
     */
    static boolean isLocal(InetSocketAddress address, String serverIp) {
        return address != null && address.getAddress() != null
                && (address.getAddress().isLoopbackAddress() || address.getAddress().getHostAddress().equals(serverIp));
    }
}
