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
import net.minecraft.network.PacketProcessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Ends the pause between two frames when a packet comes, like the game does it for a task. See {@code GameThread.pause}.
 */
@Mixin(PacketProcessor.class)
abstract class PacketProcessorMixin {
    // without it, a packet only waits for the end of the pause
    @Inject(method = "scheduleIfPossible", at = @At("RETURN"), require = 0)
    private void scenario$wakeUp(CallbackInfo info) {
        GameThread.wakeUp();
    }
}
