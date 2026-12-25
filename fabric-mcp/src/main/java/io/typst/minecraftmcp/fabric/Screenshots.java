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

import com.mojang.blaze3d.platform.NativeImage;
import io.typst.minecraftmcp.bridge.Params;
import io.typst.minecraftmcp.bridge.RpcException;
import net.minecraft.client.Screenshot;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

final class Screenshots {
    private Screenshots() {
    }

    /**
     * Synchronized, or another screenshot would restore the hidden HUD of this one.
     */
    static synchronized Object take(Params params) throws Exception {
        boolean hud = params.getBoolean("hud", true);
        int maxSize = params.getInt("maxSize", 1280);
        if (maxSize < 1) {
            throw new RpcException("maxSize has to be positive");
        }
        CompletableFuture<BufferedImage> frame = new CompletableFuture<>();
        GameThread.call(() -> {
            boolean hidden = Compat.isHudHidden();
            Compat.setHudHidden(hidden || !hud);
            GameThread.afterFrame(() -> {
                Compat.setHudHidden(hidden);
                // the pixels come some frames later
                Screenshot.takeScreenshot(Compat.mainRenderTarget(), image -> {
                    try (image) {
                        frame.complete(toBufferedImage(image));
                    } catch (Throwable e) {
                        frame.completeExceptionally(e);
                    }
                });
            });
            return null;
        });
        BufferedImage image = scaleDown(GameThread.await(frame), maxSize);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        return Map.of(
                "mimeType", "image/png",
                "data", Base64.getEncoder().encodeToString(png.toByteArray()),
                "width", image.getWidth(),
                "height", image.getHeight()
        );
    }

    private static BufferedImage toBufferedImage(NativeImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        result.setRGB(0, 0, width, height, image.getPixels(), 0, width);
        return result;
    }

    static BufferedImage scaleDown(BufferedImage image, int maxSize) {
        double scale = (double) maxSize / Math.max(image.getWidth(), image.getHeight());
        if (scale >= 1) {
            return image;
        }
        int width = Math.max(1, (int) Math.round(image.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(image.getHeight() * scale));
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = result.createGraphics();
        graphics.drawImage(image.getScaledInstance(width, height, Image.SCALE_AREA_AVERAGING), 0, 0, null);
        graphics.dispose();
        return result;
    }
}
