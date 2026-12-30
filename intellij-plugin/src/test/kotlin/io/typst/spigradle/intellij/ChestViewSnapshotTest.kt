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

package io.typst.spigradle.intellij

import io.typst.spigradle.intellij.preview.ChestViewPanel
import io.typst.spigradle.intellij.preview.RunnerEvent
import io.typst.spigradle.intellij.preview.RunnerProtocol
import io.typst.spigradle.intellij.preview.render.MinecraftAssets
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.Point
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Path
import javax.imageio.ImageIO

/**
 * Renders a runner `render` event with real Minecraft assets to a PNG for a visual check. Skipped unless
 * `-Pspigradle.snapshot.assets`, `-Pspigradle.snapshot.view` and `-Pspigradle.snapshot.out` are given.
 */
class ChestViewSnapshotTest {
    @Test
    fun `render snapshot`() {
        val assetsDir = System.getProperty("spigradle.snapshot.assets")
        val viewFile = System.getProperty("spigradle.snapshot.view")
        val out = System.getProperty("spigradle.snapshot.out")
        assumeTrue(assetsDir != null && viewFile != null && out != null)

        val view = File(viewFile).readLines(Charsets.UTF_8)
            .mapNotNull { RunnerProtocol.parse(it) as? RunnerEvent.Render }
            .first().view
        val assets = MinecraftAssets(Path.of(assetsDir!!), "snapshot", null)
        val panel = ChestViewPanel { _, _ -> }
        panel.guiScale = 3
        panel.show(view, assets)
        val size = panel.preferredSize
        panel.setSize(size.width + 240, size.height)
        write(panel, File(out!!))
        // Hover the clock (slot 13) to draw its tooltip; the GUI is centered in the panel.
        val left = (panel.width - size.width) / 2
        val hover = Point(left + (8 + 8 * 18 + 8) * 3, (18 + 0 * 18 + 8) * 3)
        panel.mouseMotionListeners.forEach {
            it.mouseMoved(MouseEvent(panel, MouseEvent.MOUSE_MOVED, 0, 0, hover.x, hover.y, 0, false))
        }
        write(panel, File(out.removeSuffix(".png") + "-hover.png"))
    }

    private fun write(panel: ChestViewPanel, file: File) {
        val image = BufferedImage(panel.width, panel.height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = java.awt.Color(0x2B2D30)
        g.fillRect(0, 0, image.width, image.height)
        panel.paint(g)
        g.dispose()
        ImageIO.write(image, "png", file)
    }
}
