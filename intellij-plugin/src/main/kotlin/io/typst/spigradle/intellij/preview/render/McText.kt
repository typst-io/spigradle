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

/** A run of text with one style, parsed from Minecraft's legacy `§` formatting codes. */
data class TextRun(
    val text: String,
    val color: Color,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underlined: Boolean = false,
    val strikethrough: Boolean = false,
    val obfuscated: Boolean = false,
)

object McText {
    val WHITE = Color(0xFFFFFF)
    val GRAY = Color(0xAAAAAA)
    val DARK_PURPLE = Color(0xAA00AA)
    val AQUA = Color(0x55FFFF)

    private val COLORS = mapOf(
        '0' to 0x000000, '1' to 0x0000AA, '2' to 0x00AA00, '3' to 0x00AAAA,
        '4' to 0xAA0000, '5' to 0xAA00AA, '6' to 0xFFAA00, '7' to 0xAAAAAA,
        '8' to 0x555555, '9' to 0x5555FF, 'a' to 0x55FF55, 'b' to 0x55FFFF,
        'c' to 0xFF5555, 'd' to 0xFF55FF, 'e' to 0xFFFF55, 'f' to 0xFFFFFF,
    )

    /**
     * Splits [text] into styled runs. Supports colors, `§l§o§n§m§k`, `§r`, and hex colors written as
     * `§x§R§R§G§G§B§B`. A color code resets the formatting, as in the game.
     */
    fun parse(text: String, defaultColor: Color = WHITE, defaultItalic: Boolean = false): List<TextRun> {
        val runs = ArrayList<TextRun>()
        var style = TextRun("", defaultColor, italic = defaultItalic)
        val buffer = StringBuilder()
        fun flush() {
            if (buffer.isNotEmpty()) {
                runs += style.copy(text = buffer.toString())
                buffer.setLength(0)
            }
        }

        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c != '§' || i + 1 >= text.length) {
                buffer.append(c)
                i++
                continue
            }
            val code = text[i + 1].lowercaseChar()
            if (code == 'x' && isHex(text, i + 2)) {
                flush()
                val hex = buildString { for (k in 0 until 6) append(text[i + 3 + k * 2]) }
                style = TextRun("", Color(hex.toInt(16)))
                i += 14
                continue
            }
            flush()
            style = when (code) {
                in COLORS -> TextRun("", Color(COLORS.getValue(code)))
                'l' -> style.copy(bold = true)
                'o' -> style.copy(italic = true)
                'n' -> style.copy(underlined = true)
                'm' -> style.copy(strikethrough = true)
                'k' -> style.copy(obfuscated = true)
                'r' -> TextRun("", defaultColor, italic = defaultItalic)
                else -> style
            }
            i += 2
        }
        flush()
        return runs
    }

    /** `§x§R§R§G§G§B§B`: six `§`+hex digit pairs follow the `§x`. */
    private fun isHex(text: String, start: Int): Boolean {
        if (start + 12 > text.length) return false
        for (k in 0 until 6) {
            val at = start + k * 2
            if (text[at] != '§' || Character.digit(text[at + 1], 16) < 0) return false
        }
        return true
    }

    fun strip(text: String): String = parse(text).joinToString("") { it.text }
}
