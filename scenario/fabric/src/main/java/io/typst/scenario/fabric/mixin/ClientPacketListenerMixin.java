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

package io.typst.scenario.fabric.mixin;

import io.typst.scenario.fabric.Chat;
import io.typst.scenario.fabric.Sync;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundAwardStatsPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerMixin {
    // the network thread calls it first, and leaves it with an exception
    @Inject(method = "setActionBarText", at = @At("RETURN"))
    private void scenario$actionBar(ClientboundSetActionBarTextPacket packet, CallbackInfo info) {
        Chat.record("action_bar", packet.text());
    }

    @Inject(method = "setTitleText", at = @At("RETURN"))
    private void scenario$title(ClientboundSetTitleTextPacket packet, CallbackInfo info) {
        Chat.record("title", packet.text());
    }

    @Inject(method = "setSubtitleText", at = @At("RETURN"))
    private void scenario$subtitle(ClientboundSetSubtitleTextPacket packet, CallbackInfo info) {
        Chat.record("subtitle", packet.text());
    }

    @Inject(method = "handleAwardStats", at = @At("RETURN"))
    private void scenario$statistics(ClientboundAwardStatsPacket packet, CallbackInfo info) {
        Sync.onStatistics();
    }
}
