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

import com.google.gson.JsonObject;
import io.typst.minecraftmcp.bridge.Params;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.numbers.NumberFormat;
import net.minecraft.network.chat.numbers.StyledFormat;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Describes the player and what they see on the screen besides the menus.
 */
final class PlayerState {
    private static final int SIDEBAR_LINES = 15;

    private PlayerState() {
    }

    private record State(double x, double y, double z, double yaw, double pitch, String dimension, String gameMode,
                         float health, int food, int hotbar, Object target, List<JsonObject> inventory, Hud hud) {
    }

    private record Position(double x, double y, double z, double yaw, double pitch, Object target) {
    }

    private record BlockTarget(String block, int x, int y, int z, String face) {
    }

    private record EntityTarget(String entity, String name, double x, double y, double z) {
    }

    private record Hud(String actionBar, String title, String subtitle, List<BossBar> bossBars, Sidebar sidebar,
                       String tabHeader, String tabFooter) {
    }

    private record BossBar(String name, float progress) {
    }

    private record Sidebar(String title, List<String> lines) {
    }

    static Object read(Params params) throws Exception {
        return GameThread.call(() -> {
            LocalPlayer player = McpClient.player();
            return new State(
                    round(player.getX()), round(player.getY()), round(player.getZ()),
                    round(Mth.wrapDegrees(player.getYRot())), round(player.getXRot()),
                    player.level().dimension().identifier().toString(),
                    Minecraft.getInstance().gameMode.getPlayerMode().getName(),
                    player.getHealth(), player.getFoodData().getFoodLevel(), player.getInventory().getSelectedSlot(),
                    target(), inventory(player.getInventory()), hud(player)
            );
        });
    }

    static Object position(LocalPlayer player) {
        return new Position(round(player.getX()), round(player.getY()), round(player.getZ()),
                round(Mth.wrapDegrees(player.getYRot())), round(player.getXRot()), target());
    }

    private static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }

    private static Object target() {
        Minecraft client = Minecraft.getInstance();
        HitResult hit = client.hitResult;
        if (hit instanceof EntityHitResult entityHit) {
            Entity entity = entityHit.getEntity();
            return new EntityTarget(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString(),
                    Texts.formatted(entity.getName()), round(entity.getX()), round(entity.getY()), round(entity.getZ()));
        }
        if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = blockHit.getBlockPos();
            return new BlockTarget(BuiltInRegistries.BLOCK.getKey(client.level.getBlockState(pos).getBlock()).toString(),
                    pos.getX(), pos.getY(), pos.getZ(), blockHit.getDirection().getSerializedName());
        }
        return null;
    }

    private static List<JsonObject> inventory(Inventory inventory) {
        List<JsonObject> result = new ArrayList<>();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (!inventory.getItem(i).isEmpty()) {
                JsonObject json = new JsonObject();
                json.addProperty("slot", i);
                result.add(Texts.addItem(json, inventory.getItem(i)));
            }
        }
        return result;
    }

    private static Hud hud(LocalPlayer player) {
        boolean hasActionBar = (int) Compat.hud("overlayMessageTime") > 0;
        boolean hasTitle = (int) Compat.hud("titleTime") > 0;
        PlayerTabOverlay tabList = (PlayerTabOverlay) Compat.hud("tabList");
        BossHealthOverlay bossBars = (BossHealthOverlay) Compat.hud("bossOverlay");
        return new Hud(
                hasActionBar ? formatted(Compat.hud("overlayMessageString")) : null,
                hasTitle ? formatted(Compat.hud("title")) : null,
                hasTitle ? formatted(Compat.hud("subtitle")) : null,
                bossBars.events.values().stream()
                        .map(it -> new BossBar(Texts.formatted(it.getName()), it.getProgress()))
                        .toList(),
                sidebar(player.level().getScoreboard()),
                formatted(tabList.header),
                formatted(tabList.footer)
        );
    }

    private static String formatted(Object text) {
        return text == null ? null : Texts.formatted((Component) text);
    }

    private static Sidebar sidebar(Scoreboard scoreboard) {
        Objective objective = scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR);
        if (objective == null) {
            return null;
        }
        NumberFormat format = objective.numberFormatOrDefault(StyledFormat.SIDEBAR_DEFAULT);
        List<String> lines = scoreboard.listPlayerScores(objective).stream()
                .filter(it -> !it.isHidden())
                .sorted(Comparator.comparing(PlayerScoreEntry::value).reversed()
                        .thenComparing(PlayerScoreEntry::owner, String.CASE_INSENSITIVE_ORDER))
                .limit(SIDEBAR_LINES)
                .map(it -> {
                    Component name = PlayerTeam.formatNameForTeam(scoreboard.getPlayersTeam(it.owner()), it.ownerName());
                    String score = Texts.formatted(it.formatValue(format));
                    return Texts.formatted(name) + (score.isEmpty() ? "" : " " + score);
                })
                .toList();
        return new Sidebar(Texts.formatted(objective.getDisplayName()), lines);
    }
}
