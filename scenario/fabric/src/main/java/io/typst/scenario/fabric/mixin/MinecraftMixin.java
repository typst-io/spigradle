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

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.typst.scenario.fabric.GameThread;
import io.typst.scenario.fabric.Keys;
import io.typst.scenario.fabric.ScenarioMod;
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

    private MinecraftMixin(String name, boolean propagatesCrashes) {
        super(name, propagatesCrashes);
    }

    @Inject(method = "run", at = @At("HEAD"))
    private void scenario$start(CallbackInfo info) {
        ScenarioMod.start();
    }

    @Inject(method = "run", at = @At("RETURN"))
    private void scenario$stop(CallbackInfo info) {
        ScenarioMod.stop();
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void scenario$tickStart(CallbackInfo info) {
        Keys.tick();
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void scenario$tickEnd(CallbackInfo info) {
        GameThread.onTickEnd();
    }

    @WrapOperation(
            method = "runTick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;renderFrame(Z)V")
    )
    private void scenario$drawInLoop(Minecraft client, boolean advanceGameTime, Operation<Void> original) {
        GameThread.drawInLoop(() -> original.call(client, advanceGameTime));
    }

    @Inject(method = "renderFrame", at = @At("HEAD"), cancellable = true)
    private void scenario$frameStart(CallbackInfo info) {
        if (GameThread.skipFrame(ScenarioMod.isPlaying(), this::scenario$handleAll)) {
            info.cancel();
        }
    }

    @Inject(method = "runTick", at = @At("RETURN"))
    private void scenario$frameEnd(boolean advanceGameTime, CallbackInfo info) {
        GameThread.onFrameEnd();
    }

    @Unique
    private void scenario$handleAll() {
        packetProcessor.processQueuedPackets();
        runAllTasks();
    }

    /**
     * Instead of the pause of the game, which nothing can end.
     */
    @WrapWithCondition(
            method = "renderFrame",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/FramerateLimiter;limitDisplayFPS(I)V")
    )
    private boolean scenario$pause(int framesPerSecond) {
        GameThread.pause(framesPerSecond, this::scenario$handleAll);
        return false;
    }

    /**
     * The game only digs with the mouse grabbed, which needs the focus.
     */
    @ModifyExpressionValue(
            method = "handleKeybinds",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/MouseHandler;isMouseGrabbed()Z")
    )
    private boolean scenario$canDig(boolean grabbed) {
        if (!Keys.isAttackHeld()) {
            return grabbed;
        }
        // a closed screen keeps the button from digging until it's released
        missTime = 0;
        return true;
    }
}
