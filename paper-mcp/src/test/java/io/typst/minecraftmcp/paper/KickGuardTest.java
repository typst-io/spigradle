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
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KickGuardTest {
    @Test
    void onlyKicksOfTheServerAreCancelled() {
        assertTrue(KickGuard.isByServer(Component.translatable("disconnect.spam")));
        assertTrue(KickGuard.isByServer(Component.translatable("multiplayer.disconnect.flying")));
        assertFalse(KickGuard.isByServer(Component.translatable("multiplayer.disconnect.idling")));
        assertFalse(KickGuard.isByServer(Component.text("Don't spam!")));
    }

    @Test
    void onlyPlayersOnThisMachineAreKept() {
        assertTrue(KickGuard.isLocal(new InetSocketAddress("127.0.0.1", 50000), ""));
        assertTrue(KickGuard.isLocal(new InetSocketAddress("::1", 50000), ""));
        assertTrue(KickGuard.isLocal(new InetSocketAddress("192.168.0.5", 50000), "192.168.0.5"));
        assertFalse(KickGuard.isLocal(new InetSocketAddress("192.168.0.5", 50000), ""));
        assertFalse(KickGuard.isLocal(new InetSocketAddress("192.168.0.6", 50000), "192.168.0.5"));
        assertFalse(KickGuard.isLocal(InetSocketAddress.createUnresolved("somewhere", 50000), ""));
        assertFalse(KickGuard.isLocal(null, ""));
    }
}
