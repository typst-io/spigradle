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

package io.typst.spigradle.intellij.preview

import com.intellij.ui.scale.JBUIScale
import io.typst.spigradle.intellij.SpigradleBundle.message
import io.typst.spigradle.intellij.preview.render.ItemRenderer
import io.typst.spigradle.intellij.preview.render.McFont
import io.typst.spigradle.intellij.preview.render.McText
import io.typst.spigradle.intellij.preview.render.MinecraftAssets
import io.typst.spigradle.intellij.preview.render.TextRun
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GradientPaint
import java.awt.Point
import java.awt.RenderingHints
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.JComponent
import javax.swing.SwingUtilities
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A chest GUI drawn like the game draws `generic_54`: the view's rows, the title, the player's inventory below and
 * a tooltip for the hovered item. Clicks on the view's slots go to [onClick] as Bukkit click type names.
 */
class ChestViewPanel(private val onClick: (slot: Int, click: String) -> Unit) : JComponent() {
    private var view: RenderedView? = null
    private var assets: MinecraftAssets? = null
    private var renderer = ItemRenderer(null)
    private var font = McFont(null)
    private var hovered: Int = -1
    private var mouse: Point? = null
    var busy: Boolean = false
        set(value) {
            field = value
            cursor = if (value) Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR) else Cursor.getDefaultCursor()
        }

    /** Size of one GUI pixel in component pixels. */
    var guiScale: Int = 3
        set(value) {
            field = value.coerceIn(1, 8)
            revalidate()
            repaint()
        }

    init {
        isFocusable = true
        isOpaque = false
        val mouseHandler = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) = track(e.point)
            override fun mouseDragged(e: MouseEvent) = track(e.point)
            override fun mouseExited(e: MouseEvent) = track(null)
            override fun mousePressed(e: MouseEvent) {
                requestFocusInWindow()
                val slot = slotAt(e.point) ?: return
                val click = when {
                    SwingUtilities.isMiddleMouseButton(e) -> "MIDDLE"
                    SwingUtilities.isRightMouseButton(e) -> if (e.isShiftDown) "SHIFT_RIGHT" else "RIGHT"
                    SwingUtilities.isLeftMouseButton(e) -> if (e.isShiftDown) "SHIFT_LEFT" else "LEFT"
                    else -> return
                }
                onClick(slot, click)
            }
        }
        addMouseListener(mouseHandler)
        addMouseMotionListener(mouseHandler)
        addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode != KeyEvent.VK_Q || hovered < 0) return
                onClick(hovered, if (e.isControlDown) "CONTROL_DROP" else "DROP")
            }
        })
    }

    fun show(view: RenderedView?, assets: MinecraftAssets?) {
        if (assets !== this.assets) {
            this.assets = assets
            renderer = ItemRenderer(assets)
            font = McFont(assets)
        }
        val resized = this.view?.rows != view?.rows
        this.view = view
        if (resized) revalidate()
        mouse?.let { track(it) }
        repaint()
    }

    private val rows get() = view?.rows ?: 6
    private val guiHeight get() = 114 + rows * 18

    override fun getPreferredSize(): Dimension = Dimension(GUI_WIDTH * guiScale, guiHeight * guiScale)

    override fun getMinimumSize(): Dimension = preferredSize

    private fun origin(): Point {
        val size = preferredSize
        return Point(max(0, (width - size.width) / 2), max(0, (height - size.height) / 2))
    }

    private fun track(point: Point?) {
        mouse = point
        val slot = point?.let(::slotAt) ?: -1
        if (slot != hovered || slot >= 0) {
            hovered = slot
            repaint()
        }
    }

    private fun slotAt(point: Point): Int? {
        val view = view ?: return null
        if (view.closed) return null
        val o = origin()
        val gx = (point.x - o.x) / guiScale.toDouble()
        val gy = (point.y - o.y) / guiScale.toDouble()
        val column = ((gx - 7) / 18).toInt()
        val row = ((gy - 17) / 18).toInt()
        if (gx < 7 || gy < 17 || column !in 0..8 || row !in 0 until view.rows) return null
        return row * 9 + column
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
            val o = origin()
            g.translate(o.x, o.y)
            paintBackground(g)
            val view = view ?: return
            val s = guiScale.toDouble()
            font.draw(g, McText.parse(view.title, TITLE_COLOR), 8 * s, 6 * s, s, false)
            font.draw(g, McText.parse(message("preview.inventory"), TITLE_COLOR), 8 * s, (guiHeight - 94) * s, s, false)
            val deviceScale = JBUIScale.sysScale(g).toDouble()
            val iconPixels = (16 * guiScale * deviceScale).roundToInt()
            for (item in view.slots) {
                if (item.slot !in 0 until view.rows * 9) continue
                val x = (8 + (item.slot % 9) * 18) * guiScale
                val y = (18 + (item.slot / 9) * 18) * guiScale
                paintItem(g, item, x, y, iconPixels)
            }
            if (hovered >= 0) {
                val x = (8 + (hovered % 9) * 18) * guiScale
                val y = (18 + (hovered / 9) * 18) * guiScale
                g.color = Color(255, 255, 255, 0x80)
                g.fillRect(x, y, 16 * guiScale, 16 * guiScale)
            }
            if (view.closed) paintClosed(g)
            val item = view.slots.firstOrNull { it.slot == hovered }
            val mouse = mouse
            if (item != null && mouse != null && !item.hideTooltip) {
                paintTooltip(g, item, mouse.x - o.x, mouse.y - o.y)
            }
        } finally {
            g.dispose()
        }
    }

    private fun paintItem(g: Graphics2D, item: RenderedSlot, x: Int, y: Int, iconPixels: Int) {
        val s = guiScale
        val icon = renderer.render(item.key, item.color, item.glint, iconPixels)
        g.drawImage(icon, x, y, 16 * s, 16 * s, null)
        val durability = item.durability
        if (durability != null && durability < 1.0) {
            val width = (13 * durability).roundToInt().coerceIn(0, 13)
            g.color = Color.BLACK
            g.fillRect(x + 2 * s, y + 13 * s, 13 * s, 2 * s)
            g.color = Color.getHSBColor((durability / 3.0).toFloat(), 1f, 1f)
            g.fillRect(x + 2 * s, y + 13 * s, width * s, s)
        }
        if (item.amount != 1) {
            val text = item.amount.toString()
            val runs = McText.parse(text, if (item.amount <= 0) Color(0xFF5555) else Color.WHITE)
            val textWidth = font.width(runs)
            font.draw(g, runs, (x / s + 17 - textWidth) * s, (y / s + 9.0) * s, s.toDouble(), true)
        }
    }

    private fun paintClosed(g: Graphics2D) {
        val s = guiScale
        g.color = Color(0, 0, 0, 0x90)
        g.fillRect(0, 0, GUI_WIDTH * s, guiHeight * s)
        val text = McText.parse(message("preview.closed.overlay"), Color.WHITE)
        val width = font.width(text)
        font.draw(g, text, (GUI_WIDTH - width) / 2 * s, (guiHeight / 2.0 - 4) * s, s.toDouble(), true)
    }

    private fun paintTooltip(g: Graphics2D, item: RenderedSlot, mouseX: Int, mouseY: Int) {
        val s = guiScale.toDouble()
        val lines = tooltipLines(item)
        val textWidth = lines.maxOf { font.width(it) }
        val textHeight = 8 + (lines.size - 1) * 10 + if (lines.size > 1) 2 else 0
        var tx = mouseX / s + 12
        var ty = mouseY / s - 12
        val maxX = max(GUI_WIDTH.toDouble(), width / s - origin().x / s)
        if (tx + textWidth + 4 > maxX) tx = max(4.0, mouseX / s - 16 - textWidth)
        if (ty < 4) ty = 4.0

        fun rect(x0: Double, y0: Double, x1: Double, y1: Double, color: Int) {
            g.color = Color(color, true)
            g.fillRect((x0 * s).toInt(), (y0 * s).toInt(), ((x1 - x0) * s).toInt(), ((y1 - y0) * s).toInt())
        }

        val x0 = tx - 3
        val y0 = ty - 4
        val x1 = tx + textWidth + 3
        val y1 = ty + textHeight + 4
        rect(x0, y0 - 1, x1, y0, BACKGROUND)
        rect(x0, y1, x1, y1 + 1, BACKGROUND)
        rect(x0, y0, x1, y1, BACKGROUND)
        rect(x0 - 1, y0, x0, y1, BACKGROUND)
        rect(x1, y0, x1 + 1, y1, BACKGROUND)
        g.paint = GradientPaint(
            0f, ((y0 + 1) * s).toFloat(), Color(BORDER_TOP, true),
            0f, ((y1 - 1) * s).toFloat(), Color(BORDER_BOTTOM, true),
        )
        g.fillRect((x0 * s).toInt(), ((y0 + 1) * s).toInt(), s.toInt(), ((y1 - y0 - 2) * s).toInt())
        g.fillRect(((x1 - 1) * s).toInt(), ((y0 + 1) * s).toInt(), s.toInt(), ((y1 - y0 - 2) * s).toInt())
        rect(x0, y0, x1, y0 + 1, BORDER_TOP)
        rect(x0, y1 - 1, x1, y1, BORDER_BOTTOM)

        var y = ty
        lines.forEachIndexed { index, line ->
            font.draw(g, line, tx * s, y * s, s, true)
            y += if (index == 0) 12 else 10
        }
    }

    private fun tooltipLines(item: RenderedSlot): List<List<TextRun>> {
        val lines = ArrayList<List<TextRun>>()
        val name = item.name?.takeIf { it.isNotEmpty() }
        lines += if (name != null) {
            McText.parse(name, Color.WHITE)
        } else {
            val defaultName = assets?.displayName(item.key) ?: item.key.substringAfter(':')
            listOf(TextRun(defaultName, if (item.glint) McText.AQUA else Color.WHITE))
        }
        item.lore.forEach { lines += McText.parse(it, McText.DARK_PURPLE, defaultItalic = true) }
        lines += listOf(TextRun(item.key, DARK_GRAY))
        item.customModelData?.let { lines += listOf(TextRun("CustomModelData: $it", DARK_GRAY)) }
        if (!item.control) lines += listOf(TextRun(message("preview.tooltip.not.control"), DARK_GRAY))
        return lines
    }

    private fun paintBackground(g: Graphics2D) {
        val s = guiScale
        val texture = assets?.image("textures/gui/container/generic_54.png")
        if (texture != null) {
            val unit = texture.width / 256.0
            val top = rows * 18 + 17
            drawRegion(g, texture, unit, 0, 0, GUI_WIDTH, top, 0, 0)
            drawRegion(g, texture, unit, 0, 126, GUI_WIDTH, 96, 0, top)
            return
        }
        paintProceduralBackground(g, s)
    }

    private fun drawRegion(g: Graphics2D, texture: BufferedImage, unit: Double, u: Int, v: Int, w: Int, h: Int, x: Int, y: Int) {
        val s = guiScale
        g.drawImage(
            texture,
            x * s, y * s, (x + w) * s, (y + h) * s,
            (u * unit).toInt(), (v * unit).toInt(), ((u + w) * unit).toInt(), ((v + h) * unit).toInt(),
            null,
        )
    }

    /** Used when textures are off: the same layout in the game's colors. */
    private fun paintProceduralBackground(g: Graphics2D, s: Int) {
        val w = GUI_WIDTH
        val h = guiHeight
        fun fill(x: Int, y: Int, width: Int, height: Int, color: Int) {
            g.color = Color(color)
            g.fillRect(x * s, y * s, width * s, height * s)
        }
        fill(1, 1, w - 2, h - 2, 0xC6C6C6)
        fill(1, 0, w - 2, 1, 0x000000); fill(1, h - 1, w - 2, 1, 0x000000)
        fill(0, 1, 1, h - 2, 0x000000); fill(w - 1, 1, 1, h - 2, 0x000000)
        fill(1, 1, w - 3, 2, 0xFFFFFF); fill(1, 1, 2, h - 3, 0xFFFFFF)
        fill(3, h - 3, w - 4, 2, 0x555555); fill(w - 3, 3, 2, h - 4, 0x555555)
        fun slot(x: Int, y: Int) {
            fill(x, y, 18, 18, 0x8B8B8B)
            fill(x, y, 17, 1, 0x373737); fill(x, y, 1, 17, 0x373737)
            fill(x + 1, y + 17, 17, 1, 0xFFFFFF); fill(x + 17, y + 1, 1, 17, 0xFFFFFF)
        }
        for (row in 0 until rows) for (column in 0 until 9) slot(7 + column * 18, 17 + row * 18)
        val inventoryTop = rows * 18 + 17 + 13
        for (row in 0 until 3) for (column in 0 until 9) slot(7 + column * 18, inventoryTop + row * 18)
        for (column in 0 until 9) slot(7 + column * 18, inventoryTop + 58)
    }

    companion object {
        private const val GUI_WIDTH = 176
        private val TITLE_COLOR = Color(0x404040)
        private val DARK_GRAY = Color(0x555555)
        private const val BACKGROUND = 0xF0100010.toInt()
        private const val BORDER_TOP = 0x505000FF
        private const val BORDER_BOTTOM = 0x5028007F
    }
}
