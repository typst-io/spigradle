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

package io.typst.scenario.fabric;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.lang.reflect.Field;

/**
 * What isn't at the same place in all the supported versions.
 * <p>
 * Minecraft 26.2 split {@code Gui}: it has the open screen, which was in {@code Minecraft}, and the new {@code Hud} has
 * everything else.
 */
final class Compat {
    private static final boolean HAS_HUD = hasField(Minecraft.getInstance().gui.getClass(), "hud");

    private Compat() {
    }

    static Screen screen() {
        Minecraft client = Minecraft.getInstance();
        return (Screen) get(HAS_HUD ? client.gui : client, "screen");
    }

    /**
     * Also a screen that the player can't close.
     */
    static void closeScreen() {
        openScreen(null);
    }

    static void openScreen(Screen screen) {
        Minecraft client = Minecraft.getInstance();
        Object owner = HAS_HUD ? client.gui : client;
        try {
            owner.getClass().getMethod("setScreen", Screen.class).invoke(owner, screen);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Whether the loading screen covers the game, e.g. for a resource pack.
     */
    static boolean isLoading() {
        Minecraft client = Minecraft.getInstance();
        return get(HAS_HUD ? client.gui : client, "overlay") != null;
    }

    static RenderTarget mainRenderTarget() {
        Minecraft client = Minecraft.getInstance();
        return (RenderTarget) get(HAS_HUD ? client.gameRenderer : client, "mainRenderTarget");
    }

    /**
     * A field of the heads-up display.
     */
    static Object hud(String field) {
        return get(hud(), field);
    }

    static boolean isHudHidden() {
        return HAS_HUD ? (boolean) hud("isHidden") : Minecraft.getInstance().options.hideGui;
    }

    static void setHudHidden(boolean hidden) {
        if (HAS_HUD) {
            set(hud(), "isHidden", hidden);
        } else {
            Minecraft.getInstance().options.hideGui = hidden;
        }
    }

    /**
     * SDL, which replaced GLFW in 26.3, has other numbers. The compiler would inline the constants.
     */
    static int inputConstant(String name) {
        try {
            return InputConstants.class.getField(name).getInt(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object hud() {
        Object gui = Minecraft.getInstance().gui;
        return HAS_HUD ? get(gui, "hud") : gui;
    }

    private static boolean hasField(Class<?> type, String name) {
        try {
            type.getDeclaredField(name);
            return true;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    private static Object get(Object owner, String name) {
        try {
            return field(owner, name).get(owner);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void set(Object owner, String name, Object value) {
        try {
            field(owner, name).set(owner, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Field field(Object owner, String name) throws NoSuchFieldException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
