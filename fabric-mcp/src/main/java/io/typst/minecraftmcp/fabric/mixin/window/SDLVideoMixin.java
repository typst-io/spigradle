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

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The game that this mod is compiled with doesn't have SDL.
 *
 * @see io.typst.minecraftmcp.fabric.HiddenWindow
 */
@Mixin(targets = "org.lwjgl.sdl.SDLVideo", remap = false)
abstract class SDLVideoMixin {
    @Unique
    private static final long minecraftmcp$FULLSCREEN = 0x1L;
    @Unique
    private static final long minecraftmcp$HIDDEN = 0x8L;

    /**
     * Asks for a hidden window right before it's created, whatever the game asked for.
     */
    @ModifyVariable(method = "nSDL_CreateWindow(JIIJ)J", at = @At("HEAD"), argsOnly = true, index = 4)
    private static long minecraftmcp$createHidden(long flags) {
        return flags & ~minecraftmcp$FULLSCREEN | minecraftmcp$HIDDEN;
    }

    // not SDL_SetWindowFullscreen: SDL doesn't show a hidden window for it, and the game would try it every frame
    @Inject(
            method = {"SDL_ShowWindow", "SDL_RaiseWindow", "SDL_MaximizeWindow", "SDL_RestoreWindow"},
            at = @At("HEAD"), cancellable = true, require = 4
    )
    private static void minecraftmcp$keepHidden(CallbackInfoReturnable<Boolean> info) {
        // the game takes false as an error
        info.setReturnValue(true);
    }
}
