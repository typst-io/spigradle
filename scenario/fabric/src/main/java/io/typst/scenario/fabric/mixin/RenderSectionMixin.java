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

import io.typst.scenario.fabric.GameThread;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Shows new terrain at once, instead of fading it in for most of a second: a screenshot would only have a haze.
 */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection")
abstract class RenderSectionMixin {
    // another version may not have it: it's only about how good the picture is
    @ModifyVariable(method = "setFadeDuration", at = @At("HEAD"), argsOnly = true, require = 0)
    private long scenario$showAtOnce(long millis) {
        return GameThread.IS_HIDDEN ? 0 : millis;
    }
}
