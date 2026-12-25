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

package io.typst.minecraftmcp.fabric.mixin.window;

import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * @see io.typst.minecraftmcp.fabric.HiddenWindow
 */
@Mixin(value = GLFW.class, remap = false)
abstract class GLFWMixin {
    /**
     * Asks for a hidden window right before it's created, whatever the game asked for.
     */
    @ModifyVariable(method = "nglfwCreateWindow(IIJJJ)J", at = @At("HEAD"), argsOnly = true, index = 4)
    private static long minecraftmcp$createHidden(long monitor) {
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        // GLFW ignores the hint for a fullscreen window, which is a window with a monitor
        return 0;
    }

    @Inject(
            method = {
                    "glfwShowWindow", "glfwFocusWindow", "glfwMaximizeWindow", "glfwRestoreWindow",
                    "glfwRequestWindowAttention",
                    // fullscreen, which the user may have turned on in a run with the window
                    "glfwSetWindowMonitor"
            },
            at = @At("HEAD"), cancellable = true, require = 6
    )
    private static void minecraftmcp$keepHidden(CallbackInfo info) {
        info.cancel();
    }
}
