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

package io.typst.minecraftmcp.fabric;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Keeps the window of the client hidden if the system property {@code minecraft.mcp.hidden} is {@code true}.
 * <p>
 * The mixins change the window library instead of the game, since the names in the game differ by version: GLFW until
 * Minecraft 26.2, and SDL since 26.3. The window is created hidden, and the calls that would show it do nothing.
 */
public final class HiddenWindow implements IMixinConfigPlugin {
    /**
     * Only the mixins for the libraries that this version of the game has.
     */
    @Override
    public List<String> getMixins() {
        if (!Boolean.getBoolean("minecraft.mcp.hidden")) {
            return List.of();
        }
        List<String> mixins = Stream.of("glfw.GLFW", "sdl.SDLVideo")
                .filter(name -> hasClass("org.lwjgl." + name))
                .map(name -> name.substring(name.indexOf('.') + 1) + "Mixin")
                .toList();
        if (mixins.isEmpty()) {
            // the window would show up without a reason
            throw new IllegalStateException("Couldn't hide the window: neither GLFW nor SDL is there");
        }
        return mixins;
    }

    private static boolean hasClass(String name) {
        return HiddenWindow.class.getClassLoader().getResource(name.replace('.', '/') + ".class") != null;
    }

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public void preApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo mixin) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo mixin) {
    }
}
