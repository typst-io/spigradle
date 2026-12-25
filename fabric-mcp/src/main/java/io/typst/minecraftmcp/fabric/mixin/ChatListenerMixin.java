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

package io.typst.minecraftmcp.fabric.mixin;

import com.mojang.authlib.GameProfile;
import io.typst.minecraftmcp.fabric.Chat;
import net.minecraft.client.multiplayer.chat.ChatListener;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Records the messages before the chat settings of the player can drop them.
 */
@Mixin(ChatListener.class)
abstract class ChatListenerMixin {
    @Inject(method = "handlePlayerChatMessage", at = @At("HEAD"))
    private void minecraftmcp$playerChat(PlayerChatMessage message, GameProfile sender, ChatType.Bound type, CallbackInfo info) {
        Chat.record("chat", type.decorate(message.decoratedContent()));
    }

    @Inject(method = "handleDisguisedChatMessage", at = @At("HEAD"))
    private void minecraftmcp$disguisedChat(Component message, ChatType.Bound type, CallbackInfo info) {
        Chat.record("chat", type.decorate(message));
    }

    @Inject(method = "handleSystemMessage", at = @At("HEAD"))
    private void minecraftmcp$systemMessage(Component message, boolean remote, CallbackInfo info) {
        Chat.record("system", message);
    }

    @Inject(method = "handleOverlay", at = @At("HEAD"))
    private void minecraftmcp$overlay(Component message, CallbackInfo info) {
        Chat.record("action_bar", message);
    }
}
