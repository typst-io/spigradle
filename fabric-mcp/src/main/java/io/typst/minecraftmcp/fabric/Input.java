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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.typst.minecraftmcp.bridge.Params;
import io.typst.minecraftmcp.bridge.RpcException;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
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
 * Presses the keys of the player, whatever they are bound to.
 */
public final class Input {
    private static final int TICK_MILLIS = 50;
    private static final Map<String, Function<Options, KeyMapping>> KEYS = new LinkedHashMap<>();

    static {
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
    }

    /**
     * The keys to keep down; only used on the main thread.
     */
    private static final Set<KeyMapping> HELD = new LinkedHashSet<>();

    private Input() {
    }

    static Object handle(Params params) throws Exception {
        List<KeyMapping> keys = parseKeys(params);
        String mode = params.getString("mode", "press");
        int ticks = Math.max(1, Math.ceilDiv(params.getInt("durationMs", TICK_MILLIS), TICK_MILLIS));
        KeyMapping inventory = Minecraft.getInstance().options.keyInventory;
        switch (mode) {
            case "press" -> {
                if (!keys.equals(List.of(inventory)) || !GameThread.call(Input::closeContainer)) {
                    press(params, keys, ticks);
                }
            }
            case "hold" -> pushDown(params, keys, true);
            case "release" -> GameThread.call(() -> {
                release(keys.isEmpty() ? List.copyOf(HELD) : keys);
                return null;
            });
            default -> throw new RpcException("mode has to be press, hold or release");
        }
        if (!params.getBoolean("waits", true)) {
            return Map.of();
        }
        GameThread.awaitTicks(1);
        return GameThread.call(() -> PlayerState.position(McpClient.player()));
    }

    private static List<KeyMapping> parseKeys(Params params) throws RpcException {
        List<KeyMapping> keys = new ArrayList<>();
        if (params.has("keys")) {
            for (JsonElement name : params.json().getAsJsonArray("keys")) {
                Function<Options, KeyMapping> key = KEYS.get(name.getAsString());
                if (key == null) {
                    throw new RpcException("Unknown key '" + name.getAsString() + "', there are: " + KEYS.keySet());
                }
                keys.add(key.apply(Minecraft.getInstance().options));
            }
        }
        return keys;
    }

    private static void press(Params params, List<KeyMapping> keys, int ticks) throws Exception {
        try {
            pushDown(params, keys, ticks > 1);
            GameThread.awaitTicks(ticks);
        } finally {
            GameThread.call(() -> {
                release(keys);
                return null;
            });
        }
    }

    /**
     * Looks and sneaks first: the server has to know it before the other keys do something.
     */
    private static void pushDown(Params params, List<KeyMapping> keys, boolean dig) throws Exception {
        Options options = Minecraft.getInstance().options;
        GameThread.call(() -> {
            prepare(params);
            if (keys.contains(options.keyShift)) {
                HELD.add(options.keyShift);
            }
            return null;
        });
        if (keys.isEmpty()) {
            return;
        }
        GameThread.awaitTicks(1);
        GameThread.call(() -> {
            // sneaking has moved the eyes
            prepare(params);
            for (KeyMapping key : keys) {
                key.clickCount++;
                // a click breaks a block as soon as the button is down for a tick
                if (key != options.keyAttack || dig) {
                    HELD.add(key);
                }
            }
            tick();
            return null;
        });
    }

    private static void prepare(Params params) throws RpcException {
        LocalPlayer player = McpClient.player();
        if (Compat.isLoading()) {
            throw new RpcException("The client is still loading resources, try again in a few seconds");
        }
        Screen screen = Compat.screen();
        if (screen != null) {
            throw new RpcException(screen.getClass().getSimpleName() + " is open, close it before using the keys");
        }
        if (params.has("hotbar")) {
            int hotbar = params.getInt("hotbar");
            if (hotbar < 0 || hotbar > 8) {
                throw new RpcException("hotbar has to be 0-8");
            }
            player.getInventory().setSelectedSlot(hotbar);
        }
        player.setYRot((float) params.getDouble("yaw", player.getYRot()));
        player.setXRot((float) Math.clamp(params.getDouble("pitch", player.getXRot()), -90, 90));
        if (params.has("lookAt")) {
            JsonObject target = params.json().getAsJsonObject("lookAt");
            player.lookAt(EntityAnchorArgument.Anchor.EYES, new Vec3(
                    target.get("x").getAsDouble(), target.get("y").getAsDouble(), target.get("z").getAsDouble()));
        }
    }

    /**
     * The inventory key also closes the menus.
     */
    private static boolean closeContainer() {
        if (Compat.screen() instanceof AbstractContainerScreen<?> screen) {
            screen.onClose();
            return true;
        }
        return false;
    }

    private static void release(List<KeyMapping> keys) {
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
            release(List.copyOf(HELD));
        } else if (Compat.screen() == null) {
            for (KeyMapping key : HELD) {
                if (!key.isDown()) {
                    key.setDown(true);
                }
            }
        }
    }

    public static boolean isAttackHeld() {
        return HELD.contains(Minecraft.getInstance().options.keyAttack);
    }
}
