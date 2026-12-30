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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GameThreadTest {
    private static final int FRAMES_PER_SECOND = 5;

    // what the server has sent, like the ones of a respawn
    private final Queue<Runnable> packets = new ArrayDeque<>();
    private final List<String> handled = new ArrayList<>();

    /**
     * Like the game, which shows the loading screen before it has the new player.
     */
    @BeforeEach
    void respawn() {
        packets.add(() -> {
            handled.add("old player");
            drawFrame();
            handled.add("new player");
        });
        packets.add(() -> handled.add("health"));
    }

    private void handleAll() {
        while (!packets.isEmpty()) {
            packets.remove().run();
        }
    }

    private void drawFrame() {
        if (!GameThread.skipFrame(false, this::handleAll)) {
            GameThread.pause(FRAMES_PER_SECOND, this::handleAll);
        }
    }

    @Test
    void aPacketThatDrawsAFrameEndsBeforeTheNextOne() {
        // the pause only lasts if a frame has just been drawn
        GameThread.drawInLoop(() -> GameThread.pause(FRAMES_PER_SECOND, () -> {
        }));
        // at the start of a pass of the game
        handleAll();
        assertEquals(List.of("old player", "new player", "health"), handled);
    }

    @Test
    void soDoesOneThatComesInThePause() {
        GameThread.drawInLoop(this::drawFrame);
        // the pause has handled them, and wasn't over after the frame in the middle of it
        assertEquals(List.of("old player", "new player", "health"), handled);
    }
}
