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

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Opening a screen moves the cursor to the center of the window. SDL, which the game uses since 26.3, does so even while
 * the user works in another window; GLFW doesn't.
 */
@Mixin(InputConstants.class)
abstract class InputConstantsMixin {
    @WrapOperation(
            method = "releaseMouse",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLMouse;SDL_WarpMouseInWindow(JFF)V"),
            // it doesn't exist before 26.3
            require = 0
    )
    private static void minecraftmcp$leaveCursor(long window, float x, float y, Operation<Void> warp) {
        if (Minecraft.getInstance().isWindowActive()) {
            warp.call(window, x, y);
        }
    }
}
