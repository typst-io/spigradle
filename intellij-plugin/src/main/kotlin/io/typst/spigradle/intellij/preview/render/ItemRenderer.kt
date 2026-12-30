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

import java.awt.image.BufferedImage
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Draws item icons the way the inventory does: flat sprites for `item/generated` models and an isometric software
 * rasterizer for block models. Without assets every item is the missing-texture checkerboard.
 */
class ItemRenderer(private val assets: MinecraftAssets?) {
    private val resolver = assets?.let(::ItemModelResolver)
    private val cache = ConcurrentHashMap<CacheKey, BufferedImage>()

    private data class CacheKey(val key: String, val color: Int?, val glint: Boolean, val size: Int)

    /** An icon of [size]x[size] pixels; one GUI pixel is `size / 16`. */
    fun render(key: String, color: Int?, glint: Boolean, size: Int): BufferedImage =
        cache.computeIfAbsent(CacheKey(key, color, glint, size)) { draw(key, color, glint, size) }

    private fun draw(key: String, color: Int?, glint: Boolean, size: Int): BufferedImage {
        val appearance = try {
            resolver?.resolve(key, color)
        } catch (e: Exception) {
            null
        }
        val image = when {
            appearance == null -> missing(size)
            appearance.model.generated || (appearance.model.elements == null && appearance.model.textures.keys.any { it.startsWith("layer") }) ->
                flat(appearance, size)

            appearance.model.elements != null -> cube(appearance, appearance.model.elements, size)
            else -> particleCube(appearance, size)
        } ?: missing(size)
        if (glint) applyGlint(image)
        return image
    }

    // ---- flat items ----

    private fun flat(appearance: ItemAppearance, size: Int): BufferedImage? {
        val layers = (0 until 8).mapNotNull { index ->
            val texture = appearance.model.texture("#layer$index") ?: return@mapNotNull null
            texture(texture)?.let { index to it }
        }
        if (layers.isEmpty()) return null
        val out = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        for ((index, sprite) in layers) {
            val tint = appearance.tints[index]
            for (y in 0 until size) {
                val sy = y * sprite.height / size
                for (x in 0 until size) {
                    val sx = x * sprite.width / size
                    var argb = sprite.getRGB(sx, sy)
                    if (argb ushr 24 == 0) continue
                    if (tint != null) argb = multiply(argb, tint, 1f)
                    out.setRGB(x, y, blend(out.getRGB(x, y), argb))
                }
            }
        }
        return out
    }

    // ---- block models ----

    private class Vertex(val x: Double, val y: Double, val z: Double, val u: Double, val v: Double)

    private fun cube(appearance: ItemAppearance, elements: List<ModelElement>, size: Int): BufferedImage? {
        val model = appearance.model
        val gui = model.gui ?: GuiTransform.BLOCK
        val out = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val depth = DoubleArray(size * size) { Double.NEGATIVE_INFINITY }
        val transform = Transform(gui)
        var drewAnything = false

        for (element in elements) {
            for ((direction, face) in element.faces) {
                val texturePath = model.texture(face.texture) ?: continue
                val texture = texture(texturePath) ?: continue
                val corners = faceCorners(element, direction)
                val uv = face.uv ?: defaultUv(element, direction)
                val uvCorners = arrayOf(
                    doubleArrayOf(uv[0], uv[1]), doubleArrayOf(uv[2], uv[1]),
                    doubleArrayOf(uv[2], uv[3]), doubleArrayOf(uv[0], uv[3]),
                )
                val turns = ((face.rotation / 90) % 4 + 4) % 4
                val vertices = corners.mapIndexed { i, corner ->
                    val rotated = element.rotation?.let { rotateElement(corner, it) } ?: corner
                    val p = transform.apply(rotated)
                    val (u, v) = uvCorners[(i - turns + 4) % 4].let { it[0] to it[1] }
                    Vertex((p[0] + 0.5) * size, (0.5 - p[1]) * size, p[2] * size, u, v)
                }
                // Outward normal in view space; faces turned away are culled as in the game.
                val ax = vertices[3].x - vertices[0].x
                val ay = -(vertices[3].y - vertices[0].y)
                val az = vertices[3].z - vertices[0].z
                val bx = vertices[1].x - vertices[0].x
                val by = -(vertices[1].y - vertices[0].y)
                val bz = vertices[1].z - vertices[0].z
                val nx = ay * bz - az * by
                val ny = az * bx - ax * bz
                val nz = ax * by - ay * bx
                val length = sqrt(nx * nx + ny * ny + nz * nz)
                if (length < 1e-9 || nz / length <= 1e-6) continue
                val shade = shade(nx / length, ny / length)
                val tint = if (face.tintIndex >= 0) appearance.tints[face.tintIndex] else null
                drewAnything = drewAnything or rasterize(out, depth, texture, vertices, tint, shade)
            }
        }
        return if (drewAnything) out else null
    }

    /** Code-drawn items (chests, heads, beds...) become a cube of their particle texture. */
    private fun particleCube(appearance: ItemAppearance, size: Int): BufferedImage? {
        val particle = appearance.model.texture("#particle") ?: return null
        val model = ResolvedModel(
            textures = mapOf("all" to particle),
            elements = listOf(
                ModelElement(
                    doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(16.0, 16.0, 16.0),
                    Direction.entries.associateWith { ModelFace(null, "#all", -1, 0) },
                    null,
                )
            ),
            gui = GuiTransform.BLOCK, generated = false, entity = false,
        )
        return cube(ItemAppearance(model, emptyMap()), model.elements!!, size)
    }

    private fun shade(nx: Double, ny: Double): Float = when {
        ny > 0.5 -> 1.0f
        nx < 0 -> 0.8f
        else -> 0.6f
    }

    private fun rasterize(
        out: BufferedImage, depth: DoubleArray, texture: BufferedImage, v: List<Vertex>, tint: Int?, shade: Float,
    ): Boolean {
        var drew = false
        for ((a, b, c) in listOf(Triple(v[0], v[1], v[2]), Triple(v[0], v[2], v[3]))) {
            val minX = max(0, floor(min(a.x, min(b.x, c.x))).toInt())
            val maxX = min(out.width - 1, floor(max(a.x, max(b.x, c.x))).toInt())
            val minY = max(0, floor(min(a.y, min(b.y, c.y))).toInt())
            val maxY = min(out.height - 1, floor(max(a.y, max(b.y, c.y))).toInt())
            val area = (b.x - a.x) * (c.y - a.y) - (c.x - a.x) * (b.y - a.y)
            if (abs(area) < 1e-9) continue
            for (py in minY..maxY) {
                val y = py + 0.5
                for (px in minX..maxX) {
                    val x = px + 0.5
                    val w0 = ((b.x - x) * (c.y - y) - (c.x - x) * (b.y - y)) / area
                    val w1 = ((c.x - x) * (a.y - y) - (a.x - x) * (c.y - y)) / area
                    val w2 = 1 - w0 - w1
                    if (w0 < -EDGE || w1 < -EDGE || w2 < -EDGE) continue
                    val z = w0 * a.z + w1 * b.z + w2 * c.z
                    val index = py * out.width + px
                    if (z < depth[index]) continue
                    val u = (w0 * a.u + w1 * b.u + w2 * c.u) / 16.0
                    val tv = (w0 * a.v + w1 * b.v + w2 * c.v) / 16.0
                    val sx = (u * texture.width).toInt().coerceIn(0, texture.width - 1)
                    val sy = (tv * texture.height).toInt().coerceIn(0, texture.height - 1)
                    var argb = texture.getRGB(sx, sy)
                    if ((argb ushr 24) < 26) continue
                    argb = multiply(argb, tint ?: -1, shade)
                    if ((argb ushr 24) > 128) depth[index] = z
                    out.setRGB(px, py, blend(out.getRGB(px, py), argb))
                    drew = true
                }
            }
        }
        return drew
    }

    private class Transform(gui: GuiTransform) {
        private val rx = Math.toRadians(gui.rotation[0])
        private val ry = Math.toRadians(gui.rotation[1])
        private val rz = Math.toRadians(gui.rotation[2])
        private val scale = gui.scale
        private val translation = gui.translation

        /** Model units (0..16) to view space, where the item spans -0.5..0.5. Rotation order as `rotationXYZ`. */
        fun apply(p: DoubleArray): DoubleArray {
            var x = (p[0] / 16.0 - 0.5) * scale[0]
            var y = (p[1] / 16.0 - 0.5) * scale[1]
            var z = (p[2] / 16.0 - 0.5) * scale[2]
            // Z
            run {
                val c = cos(rz); val s = sin(rz)
                val nx = x * c - y * s; val ny = x * s + y * c
                x = nx; y = ny
            }
            // Y
            run {
                val c = cos(ry); val s = sin(ry)
                val nx = x * c + z * s; val nz = -x * s + z * c
                x = nx; z = nz
            }
            // X
            run {
                val c = cos(rx); val s = sin(rx)
                val ny = y * c - z * s; val nz = y * s + z * c
                y = ny; z = nz
            }
            return doubleArrayOf(x + translation[0] / 16.0, y + translation[1] / 16.0, z + translation[2] / 16.0)
        }
    }

    private fun rotateElement(p: DoubleArray, rotation: ElementRotation): DoubleArray {
        val angle = Math.toRadians(rotation.angle)
        val c = cos(angle)
        val s = sin(angle)
        val x = p[0] - rotation.origin[0]
        val y = p[1] - rotation.origin[1]
        val z = p[2] - rotation.origin[2]
        val r = when (rotation.axis) {
            'x' -> doubleArrayOf(x, y * c - z * s, y * s + z * c)
            'y' -> doubleArrayOf(x * c + z * s, y, -x * s + z * c)
            else -> doubleArrayOf(x * c - y * s, x * s + y * c, z)
        }
        return doubleArrayOf(r[0] + rotation.origin[0], r[1] + rotation.origin[1], r[2] + rotation.origin[2])
    }

    // ---- textures ----

    /** `minecraft:block/stone` -> the first animation frame of `textures/block/stone.png`. */
    private fun texture(reference: String): BufferedImage? {
        val path = reference.removePrefix("minecraft:")
        if (path.contains(':')) return null // other namespaces come from resource packs
        val image = assets?.image("textures/$path.png") ?: return null
        return if (image.height > image.width && image.height % image.width == 0) {
            image.getSubimage(0, 0, image.width, image.width)
        } else image
    }

    private fun applyGlint(image: BufferedImage) {
        val glint = assets?.image("textures/misc/enchanted_glint_item.png") ?: assets?.image("textures/misc/enchanted_item_glint.png")
        val size = image.width
        for (y in 0 until size) {
            for (x in 0 until size) {
                val argb = image.getRGB(x, y)
                val alpha = argb ushr 24
                if (alpha == 0) continue
                val strength = if (glint != null) {
                    // A diagonal band of the glint texture, as in a still frame of the animation.
                    val gx = ((x + y * 0.5) * glint.width / size / 2).toInt().mod(glint.width)
                    val gy = (y * glint.height / size / 2).mod(glint.height)
                    (glint.getRGB(gx, gy) shr 16 and 0xFF) / 255.0
                } else 0.35
                val r = min(255, (argb shr 16 and 0xFF) + (strength * 128 * 0.9).roundToInt())
                val g = min(255, (argb shr 8 and 0xFF) + (strength * 64 * 0.9).roundToInt())
                val b = min(255, (argb and 0xFF) + (strength * 204 * 0.9).roundToInt())
                image.setRGB(x, y, (alpha shl 24) or (r shl 16) or (g shl 8) or b)
            }
        }
    }

    companion object {
        private const val EDGE = 1e-7

        /** The magenta and black checkerboard the game shows for missing textures. */
        fun missing(size: Int): BufferedImage {
            val out = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val half = max(1, size / 2)
            for (y in 0 until size) for (x in 0 until size) {
                val magenta = (x / half + y / half) % 2 == 0
                out.setRGB(x, y, if (magenta) 0xFFF800F8.toInt() else 0xFF000000.toInt())
            }
            return out
        }

        fun multiply(argb: Int, tint: Int, shade: Float): Int {
            val a = argb ushr 24
            val r = ((argb shr 16 and 0xFF) * (tint shr 16 and 0xFF) / 255f * shade).roundToInt()
            val g = ((argb shr 8 and 0xFF) * (tint shr 8 and 0xFF) / 255f * shade).roundToInt()
            val b = ((argb and 0xFF) * (tint and 0xFF) / 255f * shade).roundToInt()
            return (a shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
        }

        /** Source-over blending of two ARGB colors. */
        fun blend(dst: Int, src: Int): Int {
            val sa = (src ushr 24) / 255.0
            if (sa >= 1.0) return src
            val da = (dst ushr 24) / 255.0
            val oa = sa + da * (1 - sa)
            if (oa <= 0) return 0
            fun channel(shift: Int): Int {
                val s = (src shr shift and 0xFF) * sa
                val d = (dst shr shift and 0xFF) * da * (1 - sa)
                return ((s + d) / oa).roundToInt().coerceIn(0, 255)
            }
            return ((oa * 255).roundToInt() shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }

        /** Corners of a face as seen from outside: top-left, top-right, bottom-right, bottom-left. */
        fun faceCorners(e: ModelElement, d: Direction): List<DoubleArray> {
            val (x0, y0, z0) = Triple(e.from[0], e.from[1], e.from[2])
            val (x1, y1, z1) = Triple(e.to[0], e.to[1], e.to[2])
            return when (d) {
                Direction.NORTH -> listOf(p(x1, y1, z0), p(x0, y1, z0), p(x0, y0, z0), p(x1, y0, z0))
                Direction.SOUTH -> listOf(p(x0, y1, z1), p(x1, y1, z1), p(x1, y0, z1), p(x0, y0, z1))
                Direction.WEST -> listOf(p(x0, y1, z0), p(x0, y1, z1), p(x0, y0, z1), p(x0, y0, z0))
                Direction.EAST -> listOf(p(x1, y1, z1), p(x1, y1, z0), p(x1, y0, z0), p(x1, y0, z1))
                Direction.UP -> listOf(p(x0, y1, z0), p(x1, y1, z0), p(x1, y1, z1), p(x0, y1, z1))
                Direction.DOWN -> listOf(p(x0, y0, z1), p(x1, y0, z1), p(x1, y0, z0), p(x0, y0, z0))
            }
        }

        /** The UV the game derives from the element bounds when a face has none. */
        fun defaultUv(e: ModelElement, d: Direction): DoubleArray {
            val (x0, y0, z0) = Triple(e.from[0], e.from[1], e.from[2])
            val (x1, y1, z1) = Triple(e.to[0], e.to[1], e.to[2])
            return when (d) {
                Direction.DOWN -> doubleArrayOf(x0, 16 - z1, x1, 16 - z0)
                Direction.UP -> doubleArrayOf(x0, z0, x1, z1)
                Direction.NORTH -> doubleArrayOf(16 - x1, 16 - y1, 16 - x0, 16 - y0)
                Direction.SOUTH -> doubleArrayOf(x0, 16 - y1, x1, 16 - y0)
                Direction.WEST -> doubleArrayOf(z0, 16 - y1, z1, 16 - y0)
                Direction.EAST -> doubleArrayOf(16 - z1, 16 - y1, 16 - z0, 16 - y0)
            }
        }

        private fun p(x: Double, y: Double, z: Double) = doubleArrayOf(x, y, z)
    }
}
