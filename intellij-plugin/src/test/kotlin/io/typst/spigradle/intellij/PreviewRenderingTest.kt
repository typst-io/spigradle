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

import io.typst.spigradle.intellij.preview.PreviewArgument
import io.typst.spigradle.intellij.preview.RunnerEvent
import io.typst.spigradle.intellij.preview.RunnerProtocol
import io.typst.spigradle.intellij.preview.ViewPreviewService
import io.typst.spigradle.intellij.preview.ViewPreviewTarget
import io.typst.spigradle.intellij.preview.render.Direction
import io.typst.spigradle.intellij.preview.render.ItemRenderer
import io.typst.spigradle.intellij.preview.render.McText
import io.typst.spigradle.intellij.preview.render.MinecraftAssets
import io.typst.spigradle.intellij.preview.render.ModelElement
import io.typst.spigradle.preview.runner.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

class PreviewRenderingTest {
    @Test
    fun `legacy text colors, formats and hex`() {
        val runs = McText.parse("§aGreen §lBold§r plain §x§1§2§3§4§5§6hex")
        assertEquals(listOf("Green ", "Bold", " plain ", "hex"), runs.map { it.text })
        assertEquals(Color(0x55FF55), runs[0].color)
        assertTrue(runs[1].bold)
        assertEquals(Color(0x55FF55), runs[1].color)
        assertFalse(runs[2].bold)
        assertEquals(Color(0x123456), runs[3].color)
        assertEquals("Green Bold plain hex", McText.strip("§aGreen §lBold§r plain §x§1§2§3§4§5§6hex"))
    }

    @Test
    fun `a color code ends italic lore`() {
        val runs = McText.parse("plain §7gray", McText.DARK_PURPLE, defaultItalic = true)
        assertTrue(runs[0].italic)
        assertFalse(runs[1].italic)
    }

    @Test
    fun `runner render events`() {
        val payload = linkedMapOf<String, Any?>(
            "type" to "render", "title" to "§8Menu", "rows" to 3, "closed" to false, "server" to "MockBukkit 4.1",
            "slots" to listOf(
                linkedMapOf("slot" to 13, "key" to "minecraft:diamond", "amount" to 2, "name" to "§bShiny", "lore" to listOf("one"),
                    "glint" to true, "control" to true, "durability" to 0.5),
            ),
            "controlSlots" to listOf(13), "messages" to listOf("Hello"), "notes" to emptyList<String>(),
        )
        val line = "noise " + RunnerProtocol.PREFIX + Json.write(payload)
        val event = RunnerProtocol.parse(line) as RunnerEvent.Render
        assertEquals("§8Menu", event.view.title)
        assertEquals(3, event.view.rows)
        val slot = event.view.slots.single()
        assertEquals(13, slot.slot)
        assertEquals("minecraft:diamond", slot.key)
        assertEquals(2, slot.amount)
        assertEquals(listOf("one"), slot.lore)
        assertTrue(slot.glint)
        assertEquals(0.5, slot.durability!!, 1e-9)
        assertEquals(listOf("Hello"), event.view.messages)
        assertEquals(null, RunnerProtocol.parse("[Server thread/INFO]: Done"))
    }

    @Test
    fun `runner json escapes`() {
        assertEquals("""{"a":"x\"y\\z\n","b":[1,true,null],"c":1.5}""", Json.write(linkedMapOf("a" to "x\"y\\z\n", "b" to listOf(1, true, null), "c" to 1.5)))
    }

    @Test
    fun `classpath result`() {
        val result = RunnerProtocol.parseClasspath("""{"classpath":["a.jar","b"],"java":null,"agent":"m.jar","notes":["n"]}""")
        assertEquals(listOf("a.jar", "b"), result.classpath)
        assertEquals(null, result.java)
        assertEquals("m.jar", result.agent)
        assertEquals(listOf("n"), result.notes)
    }

    @Test
    fun `runner arguments and edits`() {
        val payload = linkedMapOf<String, Any?>(
            "type" to "error", "message" to "Boom", "open" to false, "edits" to linkedMapOf("page" to "=2"),
            "arguments" to listOf(
                linkedMapOf("path" to "page", "name" to "page", "type" to "int", "value" to "2", "source" to "edited", "text" to true),
                linkedMapOf(
                    "path" to "this", "name" to "this", "type" to "Menu", "value" to "Menu", "source" to "sample",
                    "children" to listOf(
                        linkedMapOf("path" to "this.tab", "name" to "tab", "type" to "Tab", "value" to "SELL", "source" to "default",
                            "choices" to listOf("=SELL", "=BUY", "null")),
                    ),
                ),
            ),
        )
        val event = RunnerProtocol.parse(RunnerProtocol.PREFIX + Json.write(payload)) as RunnerEvent.Error
        assertFalse(event.open)
        assertEquals(mapOf("page" to "=2"), event.edits)
        val (page, self) = event.arguments
        assertEquals(PreviewArgument.Source.EDITED, page.source)
        assertTrue(page.text && page.editable)
        assertFalse(self.editable)
        val tab = self.children.single()
        assertEquals(PreviewArgument.Source.DEFAULT, tab.source)
        assertEquals(listOf("SELL", "BUY", "null"), tab.choices.map(PreviewArgument::display))
    }

    @Test
    fun `argument lines for the runner`() {
        val lines = RunnerProtocol.argumentLines(
            listOf(ViewPreviewTarget.Parameter("page", false, "1"), ViewPreviewTarget.Parameter("query", true, null)),
            mapOf("this.wallet.balance()" to "=1 000"),
        )
        val decoded = lines.map { line ->
            line.split(" ").mapIndexed { i, field ->
                if (i == 0 || field == "true" || field == "false") field else String(java.util.Base64.getDecoder().decode(field))
            }
        }
        assertEquals(
            listOf(listOf("parameter", "page", "false", "1"), listOf("parameter", "query", "true"), listOf("set", "this.wallet.balance()", "=1 000")),
            decoded,
        )
    }

    @Test
    fun `minecraft version of api versions`() {
        assertEquals("26.4.1", ViewPreviewService.minecraftVersionOf("26.4.1.build.74-alpha"))
        assertEquals("1.21.11", ViewPreviewService.minecraftVersionOf("1.21.11-R0.1-SNAPSHOT"))
        assertEquals("1.8.8", ViewPreviewService.minecraftVersionOf("1.8.8-R0.1-SNAPSHOT"))
    }

    @Test
    fun `default uv matches face corners`() {
        val element = ModelElement(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(16.0, 16.0, 16.0), emptyMap(), null)
        for (direction in Direction.entries) {
            assertEquals(4, ItemRenderer.faceCorners(element, direction).size)
            assertEquals(listOf(0.0, 0.0, 16.0, 16.0), ItemRenderer.defaultUv(element, direction).toList())
        }
    }

    @Test
    fun `items render from extracted assets`() {
        val root = Files.createTempDirectory("spigradle-assets")
        try {
            texture(root, "textures/block/stone.png", 0xFF808080.toInt())
            texture(root, "textures/item/diamond.png", 0xFF00FFFF.toInt())
            write(root, "models/block/block.json", """{"display":{"gui":{"rotation":[30,225,0],"translation":[0,0,0],"scale":[0.625,0.625,0.625]}}}""")
            write(root, "models/block/cube.json", """{"parent":"block/block","elements":[{"from":[0,0,0],"to":[16,16,16],"faces":{
                "down":{"texture":"#down"},"up":{"texture":"#up"},"north":{"texture":"#north"},
                "south":{"texture":"#south"},"west":{"texture":"#west"},"east":{"texture":"#east"}}}]}""")
            write(root, "models/block/cube_all.json", """{"parent":"block/cube","textures":{"particle":"#all","down":"#all","up":"#all",
                "north":"#all","east":"#all","south":"#all","west":"#all"}}""")
            write(root, "models/block/stone.json", """{"parent":"minecraft:block/cube_all","textures":{"all":"minecraft:block/stone"}}""")
            write(root, "items/stone.json", """{"model":{"type":"minecraft:model","model":"minecraft:block/stone"}}""")
            write(root, "models/item/generated.json", """{"parent":"builtin/generated"}""")
            write(root, "models/item/diamond.json", """{"parent":"minecraft:item/generated","textures":{"layer0":"minecraft:item/diamond"}}""")
            write(root, "items/diamond.json", """{"model":{"type":"minecraft:model","model":"minecraft:item/diamond"}}""")

            val renderer = ItemRenderer(MinecraftAssets(root, "test", null))
            val diamond = renderer.render("minecraft:diamond", null, false, 32)
            assertEquals(0xFF00FFFF.toInt(), diamond.getRGB(16, 16))

            val stone = renderer.render("minecraft:stone", null, false, 64)
            val top = stone.getRGB(32, 14)
            val left = stone.getRGB(18, 40)
            val right = stone.getRGB(46, 40)
            assertEquals("corners stay empty", 0, stone.getRGB(0, 0) ushr 24)
            assertTrue("top is lit", (top and 0xFF) > (left and 0xFF))
            assertTrue("left is lighter than right", (left and 0xFF) > (right and 0xFF))

            val unknown = renderer.render("minecraft:nothing", null, false, 16)
            assertEquals(ItemRenderer.missing(16).getRGB(0, 0), unknown.getRGB(0, 0))
            assertNotNull(renderer.render("minecraft:diamond", null, true, 32))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun write(root: Path, path: String, text: String) {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    private fun texture(root: Path, path: String, argb: Int) {
        val image = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until 16) for (x in 0 until 16) image.setRGB(x, y, argb)
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        ImageIO.write(image, "png", file.toFile())
    }
}
