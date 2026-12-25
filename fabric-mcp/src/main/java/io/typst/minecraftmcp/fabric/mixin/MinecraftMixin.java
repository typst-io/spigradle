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

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.blaze3d.platform.FramerateLimitTracker;
import io.typst.minecraftmcp.fabric.GameThread;
import io.typst.minecraftmcp.fabric.Input;
import io.typst.minecraftmcp.fabric.McpClient;
import net.minecraft.client.Minecraft;
import net.minecraft.network.PacketProcessor;
import net.minecraft.util.thread.ReentrantBlockableEventLoop;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftMixin extends ReentrantBlockableEventLoop<Runnable> {
    @Shadow
    protected int missTime;
    @Shadow
    @Final
    private PacketProcessor packetProcessor;
    @Shadow
    @Final
    private FramerateLimitTracker framerateLimitTracker;

    private MinecraftMixin(String name, boolean propagatesCrashes) {
        super(name, propagatesCrashes);
    }

    @Inject(method = "run", at = @At("HEAD"))
    private void minecraftmcp$start(CallbackInfo info) {
        McpClient.start();
    }

    @Inject(method = "run", at = @At("RETURN"))
    private void minecraftmcp$stop(CallbackInfo info) {
        McpClient.stop();
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void minecraftmcp$tickStart(CallbackInfo info) {
        Input.tick();
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void minecraftmcp$tickEnd(CallbackInfo info) {
        GameThread.onTickEnd();
    }

    @Inject(method = "runTick", at = @At("RETURN"))
    private void minecraftmcp$frameEnd(boolean advanceGameTime, CallbackInfo info) {
        GameThread.onFrameEnd();
    }

    @Unique
    private void minecraftmcp$handleAll() {
        packetProcessor.processQueuedPackets();
        runAllTasks();
    }

    @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/FramerateLimiter;limitDisplayFPS(I)V"))
    private void minecraftmcp$pause(CallbackInfo info) {
        GameThread.pause(framerateLimitTracker.getFramerateLimit(), this::minecraftmcp$handleAll);
    }

    /**
     * The game only digs with the mouse grabbed, which needs the focus.
     */
    @ModifyExpressionValue(
            method = "handleKeybinds",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/MouseHandler;isMouseGrabbed()Z")
    )
    private boolean minecraftmcp$canDig(boolean grabbed) {
        if (!Input.isAttackHeld()) {
            return grabbed;
        }
        // a closed screen keeps the button from digging until it's released
        missTime = 0;
        return true;
    }
}
