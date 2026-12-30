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
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.Slot;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What isn't at the same place in all the supported versions.
 * <p>
 * Minecraft 26.2 split {@code Gui}: it has the open screen, which was in {@code Minecraft}, and the new {@code Hud} has
 * everything else.
 */
final class Compat {
    private static final boolean HAS_HUD = hasField(Minecraft.getInstance().gui.getClass(), "hud");

    // of a method that this version doesn't have
    private static final Object MISSING = new Object();
    // by their names: none that is used here has several with the same one
    private static final ClassValue<Map<String, Optional<Method>>> METHODS = new ClassValue<>() {
        @Override
        protected Map<String, Optional<Method>> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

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

    /**
     * Finds what the crosshair is at now, which the game only does in each tick and frame.
     *
     * @return false if this version has it elsewhere, so that a tick has to do it, like for the ones below
     */
    static boolean pick() {
        return call(Minecraft.getInstance(), "pick", new Class[]{float.class}, 1F) != MISSING;
    }

    /**
     * Does what the player has clicked in the world, like a tick.
     */
    static boolean handleKeybinds() {
        return call(Minecraft.getInstance(), "handleKeybinds", new Class[0]) != MISSING;
    }

    /**
     * Tells the server which slot of the hotbar is selected, like a tick.
     */
    static boolean sendSelectedSlot() {
        return call(Minecraft.getInstance().gameMode, "ensureHasSentCarriedItem", new Class[0]) != MISSING;
    }

    /**
     * Tells the server where the player looks, like a tick. It also does if the client has told the same before: a teleport
     * may have changed it since then, which the client doesn't remember before its next tick.
     */
    static boolean sendRotation(LocalPlayer player) {
        // the server ignores it before
        if (!hasLoaded(player)) {
            return false;
        }
        try {
            field(player, "yRotLast").setFloat(player, Float.NaN);
        } catch (ReflectiveOperationException e) {
            return false;
        }
        return call(player, "sendPosition", new Class[0]) != MISSING;
    }

    /**
     * Whether the world around the player is there.
     */
    static boolean hasLoaded(LocalPlayer player) {
        return Boolean.TRUE.equals(call(player.connection, "hasClientLoaded", new Class[0]));
    }

    /**
     * How many parts of the terrain the last frame had, or -1 if some that should be there are still being built.
     */
    static int countTerrain() {
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || Boolean.FALSE.equals(call(client.levelRenderer, "hasRenderedAllSections", new Class[0]))) {
            return client.level == null ? 0 : -1;
        }
        return call(client.levelRenderer, "countRenderedSections", new Class[0]) instanceof Integer count ? count : 0;
    }

    /**
     * Finds the slot below the mouse, which the menu only does while it's drawn. The keys use it, e.g. to drop an item.
     */
    static boolean updateHoveredSlot(AbstractContainerScreen<?> screen, double x, double y) {
        Object found = call(screen, "getHoveredSlot", new Class[]{double.class, double.class}, x, y);
        if (found == MISSING) {
            return false;
        }
        Slot before = screen.hoveredSlot;
        screen.hoveredSlot = (Slot) found;
        return before == null || before == found || call(screen, "onStopHovering", new Class[]{Slot.class}, before) != MISSING;
    }

    /**
     * @return what the method returns, or {@link #MISSING}
     */
    private static Object call(Object owner, String name, Class<?>[] parameters, Object... args) {
        Optional<Method> method = METHODS.get(owner.getClass()).computeIfAbsent(name, key -> find(owner.getClass(), name, parameters));
        try {
            return method.isPresent() ? method.get().invoke(owner, args) : MISSING;
        } catch (InvocationTargetException e) {
            throw e.getCause() instanceof RuntimeException cause ? cause : new IllegalStateException(e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Optional<Method> find(Class<?> owner, String name, Class<?>[] parameters) {
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name, parameters);
                method.setAccessible(true);
                return Optional.of(method);
            } catch (NoSuchMethodException e) {
                // it may be inherited
            }
        }
        return Optional.empty();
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
