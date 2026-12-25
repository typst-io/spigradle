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

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class ScreenshotsTest {
    @Test
    void scalesTheLongEdge() {
        assertSize(1280, 720, scale(1920, 1080, 1280));
        assertSize(720, 1280, scale(1080, 1920, 1280));
        assertSize(100, 1, scale(1000, 3, 100));
    }

    @Test
    void neverScalesUp() {
        BufferedImage image = new BufferedImage(854, 480, BufferedImage.TYPE_INT_RGB);

        assertSame(image, Screenshots.scaleDown(image, 1280));
        assertSame(image, Screenshots.scaleDown(image, 854));
    }

    @Test
    void averagesPixels() {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 2, 2, new int[]{0xFF0000, 0x000000, 0x000000, 0xFF0000}, 0, 2);

        assertEquals(0x7F, new java.awt.Color(Screenshots.scaleDown(image, 1).getRGB(0, 0)).getRed(), 1);
    }

    private static BufferedImage scale(int width, int height, int maxSize) {
        return Screenshots.scaleDown(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), maxSize);
    }

    private static void assertSize(int width, int height, BufferedImage image) {
        assertEquals(width + "x" + height, image.getWidth() + "x" + image.getHeight());
    }
}
