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

import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Leaves the mouse to the user, who works in other windows while an AI plays, until they click into the game.
 * <p>
 * The game grabs the mouse whenever a screen is closed while its window has the focus. It believes to have the focus
 * until the window loses it, which never happens to a hidden window.
 */
@Mixin(MouseHandler.class)
abstract class MouseHandlerMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Unique
    private boolean minecraftmcp$isClicked;

    @Shadow
    public abstract void releaseMouse();

    @Inject(method = "onButton", at = @At("HEAD"))
    private void minecraftmcp$click(CallbackInfo info) {
        minecraftmcp$isClicked = true;
    }

    @Inject(method = "grabMouse", at = @At("HEAD"), cancellable = true)
    private void minecraftmcp$leaveMouse(CallbackInfo info) {
        if (!minecraftmcp$isClicked) {
            info.cancel();
        }
    }

    /**
     * The window can get the focus back by itself, e.g. when the user closes another one, so they have to click again.
     */
    @Inject(method = "handleAccumulatedMovement", at = @At("HEAD"))
    private void minecraftmcp$forgetClick(CallbackInfo info) {
        if (!minecraft.isWindowActive()) {
            minecraftmcp$isClicked = false;
            releaseMouse();
        }
    }
}
