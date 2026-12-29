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

package io.typst.scenario;

import java.util.List;

/**
 * The player as the client sees it.
 *
 * @param selectedSlot 0-8
 * @param target       what the crosshair is at, or null
 * @param sidebar      the scoreboard, or null
 */
public record State(double x, double y, double z, double yaw, double pitch, String dimension, String gameMode, double health,
                    int food, int selectedSlot, List<Item> inventory, Target target, Sidebar sidebar, List<BossBar> bossBars,
                    String tabHeader, String tabFooter) {
    /**
     * @param block  the id of the block, or null for an entity
     * @param entity the id of the entity, or null for a block
     * @param name   of the entity
     * @param face   of the block, e.g. {@code north}
     */
    public record Target(String block, String entity, String name, double x, double y, double z, String face) {
        @Override
        public String toString() {
            return (block != null ? block : entity + " \"" + name + '"') + " at " + x + ", " + y + ", " + z
                    + (face == null ? "" : ", " + face);
        }
    }

    public record Sidebar(String title, List<String> lines) {
    }

    /**
     * @param progress 0-1
     */
    public record BossBar(String name, double progress) {
    }
}
