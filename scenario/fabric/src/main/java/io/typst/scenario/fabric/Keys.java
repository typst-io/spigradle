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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import io.typst.scenario.bridge.Params;
import io.typst.scenario.bridge.RpcException;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Presses the keys and the mouse buttons of the player, whatever they are bound to: on the open screen, or in the world.
 */
public final class Keys {
    static final String ESCAPE = "escape";
    private static final Map<String, Function<Options, KeyMapping>> KEYS = new LinkedHashMap<>();
    // they do nothing on a screen
    private static final Set<String> MOVING = Set.of("forward", "back", "left", "right", "jump");

    static {
        KEYS.put("left_click", options -> options.keyAttack);
        KEYS.put("right_click", options -> options.keyUse);
        KEYS.put("shift", options -> options.keyShift);
        KEYS.put("ctrl", options -> options.keySprint);
        KEYS.put("forward", options -> options.keyUp);
        KEYS.put("back", options -> options.keyDown);
        KEYS.put("left", options -> options.keyLeft);
        KEYS.put("right", options -> options.keyRight);
        KEYS.put("jump", options -> options.keyJump);
        KEYS.put("sneak", options -> options.keyShift);
        KEYS.put("sprint", options -> options.keySprint);
        KEYS.put("attack", options -> options.keyAttack);
        KEYS.put("use", options -> options.keyUse);
        KEYS.put("pick", options -> options.keyPickItem);
        KEYS.put("drop", options -> options.keyDrop);
        KEYS.put("swap_hands", options -> options.keySwapOffhand);
        KEYS.put("inventory", options -> options.keyInventory);
        for (int i = 0; i < 9; i++) {
            int slot = i;
            KEYS.put("hotbar." + (i + 1), options -> options.keyHotbarSlots[slot]);
        }
    }

    /**
     * The keys to keep down; only used on the main thread.
     */
    private static final Set<KeyMapping> HELD = new LinkedHashSet<>();

    private Keys() {
    }

    private static Options options() {
        return Minecraft.getInstance().options;
    }

    static Object handle(Params params) throws Exception {
        List<String> names = new ArrayList<>();
        for (JsonElement name : params.json().getAsJsonArray("keys")) {
            names.add(name.getAsString());
        }
        String mode = params.getString("mode");
        if (names.contains(ESCAPE)) {
            pressEscape(names, mode);
            return Map.of();
        }
        for (String name : names) {
            if (!KEYS.containsKey(name)) {
                throw new RpcException("Unknown key '" + name + "', there are: " + KEYS.keySet() + " and " + ESCAPE);
            }
        }
        List<KeyMapping> keys = names.stream().map(name -> KEYS.get(name).apply(options())).toList();
        if (mode.equals("release")) {
            GameThread.call(() -> {
                release(keys);
                return null;
            });
        } else if (GameThread.call(() -> pressOnScreen(names, keys, mode.equals("hold")))) {
            return Map.of();
        } else if (mode.equals("hold")) {
            pushDown(keys, true);
        } else {
            press(keys);
        }
        // the client tells the server in its next tick
        GameThread.awaitTicks(1);
        return Map.of();
    }

    private static void pressEscape(List<String> names, String mode) throws Exception {
        if (names.size() > 1 || !mode.equals("press")) {
            throw new RpcException(ESCAPE + " can only be pressed, and alone");
        }
        GameThread.call(() -> {
            Screens.close(false);
            return null;
        });
    }

    /**
     * @param isHeld whether the buttons stay down
     * @return false if no screen is open, so that the keys belong to the world
     */
    private static boolean pressOnScreen(List<String> names, List<KeyMapping> keys, boolean isHeld) throws RpcException {
        boolean clicks = keys.contains(options().keyAttack) || keys.contains(options().keyUse);
        if (!clicks) {
            Mouse.closeChat();
        }
        Screen screen = Compat.screen();
        if (screen == null) {
            return false;
        }
        for (String name : names) {
            if (MOVING.contains(name) && Minecraft.getInstance().player == null) {
                throw new RpcException("The player isn't in a world yet, so '" + name + "' does nothing. Only the open "
                        + screen.getClass().getSimpleName() + " can be used");
            }
            if (MOVING.contains(name)) {
                throw new RpcException(screen.getClass().getSimpleName() + " is open, so '" + name + "' does nothing. "
                        + Screens.describeWayOut(screen));
            }
        }
        int modifiers = modifiersOf(keys);
        for (KeyMapping key : keys) {
            if (key == options().keyShift || key == options().keySprint) {
                if (isHeld) {
                    HELD.add(key);
                }
            } else {
                pressOn(screen, key, modifiers, isHeld);
            }
        }
        return true;
    }

    private static int modifiersOf(List<KeyMapping> keys) {
        Set<KeyMapping> down = new LinkedHashSet<>(HELD);
        down.addAll(keys);
        return (down.contains(options().keyShift) ? Compat.inputConstant("MOD_SHIFT") : 0)
                | (down.contains(options().keySprint) ? Compat.inputConstant("MOD_CONTROL") : 0);
    }

    private static void pressOn(Screen screen, KeyMapping key, int modifiers, boolean isHeld) throws RpcException {
        InputConstants.Key bound = InputConstants.getKey(key.saveString());
        if (key == options().keyAttack || key == options().keyUse || bound.getType() == InputConstants.Type.MOUSE) {
            Mouse.press(key == options().keyAttack ? Compat.inputConstant("MOUSE_BUTTON_LEFT")
                    : key == options().keyUse ? Compat.inputConstant("MOUSE_BUTTON_RIGHT") : bound.getValue(), modifiers);
            if (!isHeld) {
                Mouse.release();
            }
            return;
        }
        KeyEvent event = new KeyEvent(bound.getValue(), 0, modifiers);
        screen.keyPressed(event);
        screen.keyReleased(event);
    }

    private static void press(List<KeyMapping> keys) throws Exception {
        try {
            pushDown(keys, false);
            GameThread.awaitTicks(1);
        } finally {
            GameThread.call(() -> {
                releaseInWorld(keys);
                return null;
            });
        }
    }

    /**
     * Sneaks first: the server has to know it before the other keys do something.
     */
    private static void pushDown(List<KeyMapping> keys, boolean dig) throws Exception {
        GameThread.call(() -> {
            requireInWorld();
            if (keys.contains(options().keyShift)) {
                HELD.add(options().keyShift);
            }
            return null;
        });
        GameThread.awaitTicks(1);
        GameThread.call(() -> {
            requireInWorld();
            for (KeyMapping key : keys) {
                key.clickCount++;
                // a click breaks a block as soon as the button is down for a tick
                if (key != options().keyAttack || dig) {
                    HELD.add(key);
                }
            }
            tick();
            return null;
        });
    }

    private static LocalPlayer requireInWorld() throws RpcException {
        LocalPlayer player = ScenarioMod.player();
        if (Compat.isLoading()) {
            throw new RpcException("The client is still loading resources, try again in a few seconds");
        }
        Mouse.closeChat();
        Screen screen = Compat.screen();
        if (screen != null) {
            throw new RpcException(screen.getClass().getSimpleName() + " is open. " + Screens.describeWayOut(screen));
        }
        return player;
    }

    static Object look(Params params) throws Exception {
        JsonObject at = params.json();
        GameThread.call(() -> {
            requireInWorld().lookAt(EntityAnchorArgument.Anchor.EYES,
                    new Vec3(at.get("x").getAsDouble(), at.get("y").getAsDouble(), at.get("z").getAsDouble()));
            return null;
        });
        // the client tells the server in its next tick
        GameThread.awaitTicks(1);
        return Map.of();
    }

    /**
     * Closes what is open and lets go of everything, so that nothing of a scenario is left for the next one.
     */
    static Object reset(Params params) throws Exception {
        GameThread.call(() -> {
            release(List.of());
            Screens.close(true);
            Mouse.reset();
            // a click on a message must not find the one of the last scenario
            ((ChatComponent) Compat.hud("chat")).clearMessages(false);
            return null;
        });
        GameThread.awaitTicks(1);
        return Map.of();
    }

    /**
     * @param keys empty for all
     */
    private static void release(List<KeyMapping> keys) {
        if (keys.isEmpty() || keys.contains(options().keyAttack) || keys.contains(options().keyUse)) {
            Mouse.release();
        }
        releaseInWorld(keys.isEmpty() ? List.copyOf(HELD) : keys);
        if (keys.isEmpty()) {
            // the ones that java.execute has pressed too
            KeyMapping.releaseAll();
        }
    }

    private static void releaseInWorld(List<KeyMapping> keys) {
        for (KeyMapping key : keys) {
            HELD.remove(key);
            key.setDown(false);
            if (key.isDown()) {
                // the option to toggle it instead of holding it is on
                key.setDown(true);
            }
        }
    }

    /**
     * Keeps the keys down: the game releases them when a screen opens or the window loses the focus.
     */
    public static void tick() {
        if (HELD.isEmpty()) {
            return;
        }
        if (Minecraft.getInstance().player == null) {
            releaseInWorld(List.copyOf(HELD));
        } else if (Compat.screen() == null) {
            for (KeyMapping key : HELD) {
                if (!key.isDown()) {
                    key.setDown(true);
                }
            }
        }
    }

    public static boolean isAttackHeld() {
        // java.execute presses it by itself
        return HELD.contains(options().keyAttack) || options().keyAttack.isDown();
    }
}
