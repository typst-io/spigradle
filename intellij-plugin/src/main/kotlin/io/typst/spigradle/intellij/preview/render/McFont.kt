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

package io.typst.spigradle.intellij.preview.render

import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage

/**
 * Text in the game's 8px font, taken from `textures/font/ascii.png` for printable ASCII. Other characters, such as
 * Hangul, use an AWT font at the same height. All sizes are in GUI pixels and multiplied by the scale.
 */
class McFont(assets: MinecraftAssets?) {
    private val sheet: BufferedImage? = assets?.image("textures/font/ascii.png")
    private val cell = (sheet?.width ?: 128) / 16
    private val widths = IntArray(256) { code -> glyphWidth(code) }
    private val glyphs = HashMap<Long, BufferedImage>()
    private val fallbackFont = Font(Font.SANS_SERIF, Font.PLAIN, 10)

    private fun hasGlyph(c: Char) = sheet != null && c.code in 33..126

    private fun glyphWidth(code: Int): Int {
        val image = sheet ?: return 0
        if (code !in 33..126) return 0
        val x0 = (code % 16) * cell
        val y0 = (code / 16) * cell
        for (x in cell - 1 downTo 0) {
            for (y in 0 until cell) {
                if (image.getRGB(x0 + x, y0 + y) ushr 24 != 0) return (x + 1) * 8 / cell
            }
        }
        return 0
    }

    /** Advance of a character in GUI pixels, without the bold extra pixel. */
    private fun advance(c: Char, g: Graphics2D?): Double = when {
        c == ' ' -> 4.0
        hasGlyph(c) -> widths[c.code] + 1.0
        else -> {
            val metrics = (g ?: SCRATCH).getFontMetrics(fallbackFont)
            metrics.charWidth(c) * 8.0 / fallbackFont.size + 1
        }
    }

    fun width(runs: List<TextRun>): Double = runs.sumOf { run ->
        run.text.sumOf { advance(it, null) + if (run.bold) 1.0 else 0.0 }
    }

    fun width(text: String): Double = width(McText.parse(text))

    /** Draws [runs] with the top-left corner at ([x], [y]), both in device pixels. */
    fun draw(g: Graphics2D, runs: List<TextRun>, x: Double, y: Double, scale: Double, shadow: Boolean) {
        if (shadow) drawRuns(g, runs, x + scale, y + scale, scale, true)
        drawRuns(g, runs, x, y, scale, false)
    }

    private fun drawRuns(g: Graphics2D, runs: List<TextRun>, x: Double, y: Double, scale: Double, shadow: Boolean) {
        var cursor = x
        for (run in runs) {
            val color = if (shadow) shadowOf(run.color) else run.color
            val start = cursor
            for (c in run.text) {
                val step = advance(c, g) * scale
                if (c != ' ') {
                    drawChar(g, c, cursor, y, scale, color, run.italic)
                    if (run.bold) drawChar(g, c, cursor + scale, y, scale, color, run.italic)
                }
                cursor += step + if (run.bold) scale else 0.0
            }
            g.color = color
            if (run.underlined) g.fillRect(start.toInt(), (y + 8 * scale).toInt(), (cursor - start).toInt(), scale.toInt().coerceAtLeast(1))
            if (run.strikethrough) g.fillRect(start.toInt(), (y + 3.5 * scale).toInt(), (cursor - start).toInt(), scale.toInt().coerceAtLeast(1))
        }
    }

    private fun drawChar(g: Graphics2D, c: Char, x: Double, y: Double, scale: Double, color: Color, italic: Boolean) {
        if (hasGlyph(c)) {
            val glyph = glyph(c, color)
            val size = (8 * scale).toInt()
            if (italic) {
                // The game slants glyphs by moving the top half one pixel to the right.
                val half = glyph.height / 2
                g.drawImage(glyph.getSubimage(0, 0, glyph.width, half), (x + scale).toInt(), y.toInt(), size, size / 2, null)
                g.drawImage(glyph.getSubimage(0, half, glyph.width, glyph.height - half), x.toInt(), (y + size / 2).toInt(), size, size - size / 2, null)
            } else {
                g.drawImage(glyph, x.toInt(), y.toInt(), size, size, null)
            }
            return
        }
        val old = g.font
        val font = fallbackFont.deriveFont(if (italic) Font.ITALIC else Font.PLAIN, (9.5 * scale).toFloat())
        g.font = font
        g.color = color
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF)
        g.drawString(c.toString(), x.toFloat(), (y + 7.5 * scale).toFloat())
        g.font = old
    }

    private fun glyph(c: Char, color: Color): BufferedImage = glyphs.getOrPut((c.code.toLong() shl 32) or (color.rgb.toLong() and 0xFFFFFFFFL)) {
        val image = sheet!!
        val out = BufferedImage(cell, cell, BufferedImage.TYPE_INT_ARGB)
        val x0 = (c.code % 16) * cell
        val y0 = (c.code / 16) * cell
        for (y in 0 until cell) for (x in 0 until cell) {
            val alpha = image.getRGB(x0 + x, y0 + y) ushr 24
            if (alpha != 0) out.setRGB(x, y, (alpha shl 24) or (color.rgb and 0xFFFFFF))
        }
        out
    }

    companion object {
        private val SCRATCH: Graphics2D = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics()

        /** Text shadows are the text color at a quarter of the brightness. */
        fun shadowOf(color: Color) = Color(color.red / 4, color.green / 4, color.blue / 4)
    }
}
