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

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import io.typst.scenario.bridge.Params;
import io.typst.scenario.bridge.RpcException;
import net.minecraft.client.Screenshot;

import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

final class Screenshots {
    // the game only finds what is behind some terrain after it was drawn
    private static final int STEADY_FRAMES = 5;
    private static final int MAX_LOADING_FRAMES = 100;

    // these are only used on the main thread
    private static int terrain;
    private static int steadyFrames;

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
        CompletableFuture<Pixels> frame = new CompletableFuture<>();
        GameThread.call(() -> {
            draw(hud, frame, MAX_LOADING_FRAMES);
            return null;
        });
        BufferedImage image = scaleDown(GameThread.await(frame).toImage(), maxSize);
        return Map.of(
                "mimeType", "image/png",
                "data", Base64.getEncoder().encodeToString(toPng(image)),
                "width", image.getWidth(),
                "height", image.getHeight()
        );
    }

    /**
     * Called after each frame.
     */
    static void watchTerrain() {
        int before = terrain;
        terrain = Compat.countTerrain();
        steadyFrames = terrain >= 0 && terrain == before ? steadyFrames + 1 : 0;
    }

    /**
     * @param framesLeft few frames are drawn while nobody looks, and they load the terrain, so it may take some more if the
     *                   player has moved or turned
     */
    private static void draw(boolean hud, CompletableFuture<Pixels> result, int framesLeft) {
        boolean hidden = Compat.isHudHidden();
        Compat.setHudHidden(hidden || !hud);
        GameThread.afterFrame(() -> {
            Compat.setHudHidden(hidden);
            if (framesLeft > 0 && steadyFrames < STEADY_FRAMES) {
                draw(hud, result, framesLeft - 1);
                return;
            }
            // the pixels come some frames later
            GameThread.hurry(result);
            try {
                read(Compat.mainRenderTarget(), result);
            } catch (LinkageError e) {
                // another version has it elsewhere
                readSlowly(Compat.mainRenderTarget(), result);
            }
        });
    }

    /**
     * @param abgr each pixel, from the lowest row to the highest
     */
    private record Pixels(int width, int height, int[] abgr) {
        BufferedImage toImage() {
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            int[] rgb = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
            for (int y = 0; y < height; y++) {
                int from = (height - 1 - y) * width;
                for (int x = 0; x < width; x++) {
                    int pixel = abgr[from + x];
                    rgb[y * width + x] = (pixel & 0xFF) << 16 | pixel & 0xFF00 | pixel >> 16 & 0xFF;
                }
            }
            return image;
        }
    }

    /**
     * Like {@link Screenshot#takeScreenshot}, but all the pixels at once: the game stands still for 0.1 s if it reads each
     * by itself.
     */
    private static void read(RenderTarget target, CompletableFuture<Pixels> result) {
        int width = target.width;
        int height = target.height;
        GpuTexture texture = target.getColorTexture();
        GpuDevice device = RenderSystem.getDevice();
        GpuBuffer buffer = device.createBuffer(() -> "Screenshot buffer", GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST,
                (long) width * height * Integer.BYTES);
        CommandEncoder encoder = device.createCommandEncoder();
        encoder.copyTextureToBuffer(texture, buffer, 0, () -> {
            try (buffer; GpuBuffer.MappedView view = encoder.mapBuffer(buffer, true, false)) {
                int[] pixels = new int[width * height];
                view.data().asIntBuffer().get(pixels);
                result.complete(new Pixels(width, height, pixels));
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        }, 0);
    }

    private static void readSlowly(RenderTarget target, CompletableFuture<Pixels> result) {
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                int width = image.getWidth();
                int height = image.getHeight();
                int[] argb = image.getPixels();
                int[] abgr = new int[argb.length];
                for (int i = 0; i < argb.length; i++) {
                    int pixel = argb[i];
                    abgr[(height - 1 - i / width) * width + i % width] = (pixel & 0xFF) << 16 | pixel & 0xFF00 | pixel >> 16 & 0xFF;
                }
                result.complete(new Pixels(width, height, abgr));
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
    }

    /**
     * Like {@code ImageIO}, which takes much longer to make the file a little smaller.
     *
     * @param image of {@link BufferedImage#TYPE_INT_RGB}
     */
    static byte[] toPng(BufferedImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        // each row begins with its filter: 2 is the difference to the row above
        byte[] rows = new byte[height * (1 + 3 * width)];
        int at = 0;
        for (int y = 0; y < height; y++) {
            rows[at++] = 2;
            for (int x = 0; x < width; x++) {
                int pixel = pixels[y * width + x];
                int above = y == 0 ? 0 : pixels[(y - 1) * width + x];
                rows[at++] = (byte) ((pixel >> 16) - (above >> 16));
                rows[at++] = (byte) ((pixel >> 8) - (above >> 8));
                rows[at++] = (byte) (pixel - above);
            }
        }
        ByteBuffer header = ByteBuffer.allocate(13).putInt(width).putInt(height);
        // 8 bits for each of red, green and blue
        header.put((byte) 8).put((byte) 2);
        ByteArrayOutputStream png = new ByteArrayOutputStream(rows.length / 4);
        png.writeBytes(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        writeChunk(png, "IHDR", header.array(), header.capacity());
        try (Deflater deflater = new Deflater(Deflater.BEST_SPEED)) {
            deflater.setInput(rows);
            deflater.finish();
            byte[] compressed = new byte[rows.length + rows.length / 1000 + 64];
            writeChunk(png, "IDAT", compressed, deflater.deflate(compressed));
        }
        writeChunk(png, "IEND", new byte[0], 0);
        return png.toByteArray();
    }

    private static void writeChunk(ByteArrayOutputStream png, String type, byte[] data, int length) {
        byte[] name = type.getBytes(StandardCharsets.US_ASCII);
        CRC32 checksum = new CRC32();
        checksum.update(name);
        checksum.update(data, 0, length);
        png.writeBytes(ByteBuffer.allocate(4).putInt(length).array());
        png.writeBytes(name);
        png.write(data, 0, length);
        png.writeBytes(ByteBuffer.allocate(4).putInt((int) checksum.getValue()).array());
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
