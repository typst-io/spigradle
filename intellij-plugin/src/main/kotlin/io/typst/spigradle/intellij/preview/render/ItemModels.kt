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

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** A cuboid of a block model, in model units (0..16). */
data class ModelElement(
    val from: DoubleArray,
    val to: DoubleArray,
    val faces: Map<Direction, ModelFace>,
    val rotation: ElementRotation?,
)

data class ModelFace(val uv: DoubleArray?, val texture: String, val tintIndex: Int, val rotation: Int)

data class ElementRotation(val origin: DoubleArray, val axis: Char, val angle: Double)

data class GuiTransform(val rotation: DoubleArray, val translation: DoubleArray, val scale: DoubleArray) {
    companion object {
        val IDENTITY = GuiTransform(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(1.0, 1.0, 1.0))
        val BLOCK = GuiTransform(doubleArrayOf(30.0, 225.0, 0.0), doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.625, 0.625, 0.625))
    }
}

enum class Direction(val json: String, val shade: Float) {
    DOWN("down", 0.5f), UP("up", 1.0f), NORTH("north", 0.8f), SOUTH("south", 0.8f), WEST("west", 0.6f), EAST("east", 0.6f);

    companion object {
        fun of(name: String): Direction? = entries.firstOrNull { it.json == name }
    }
}

/** A model after following its parents. */
data class ResolvedModel(
    /** Texture variables, e.g. `all -> minecraft:block/stone`. */
    val textures: Map<String, String>,
    val elements: List<ModelElement>?,
    val gui: GuiTransform?,
    /** The chain ends in `builtin/generated`: a flat sprite made of `layerN` textures. */
    val generated: Boolean,
    /** The chain ends in `builtin/entity`: drawn by code in the game (chests, heads, beds...). */
    val entity: Boolean,
) {
    fun texture(reference: String): String? {
        var current = reference
        repeat(8) {
            if (!current.startsWith("#")) return current
            current = textures[current.removePrefix("#")] ?: return null
        }
        return null
    }
}

/** How a slot item is drawn: which model, with which tint per tint index. */
data class ItemAppearance(val model: ResolvedModel, val tints: Map<Int, Int>)

/**
 * Follows `items/<id>.json` (1.21.4+) or `models/item/<id>.json` down to textures. Unknown or code-drawn items fall back
 * to their particle texture.
 */
class ItemModelResolver(private val assets: MinecraftAssets) {

    fun resolve(key: String, dyeColor: Int?): ItemAppearance? {
        val path = key.substringAfter(':')
        val definition = assets.json("items/$path.json")
        if (definition != null) {
            val node = definition["model"] as? JsonObject ?: return null
            val (modelRef, tintSpecs) = pickModel(node) ?: return null
            val model = loadModel(modelRef) ?: return null
            return ItemAppearance(model, tints(tintSpecs, dyeColor))
        }
        val model = loadModel("minecraft:item/$path") ?: loadModel("minecraft:block/$path") ?: return null
        return ItemAppearance(model, legacyTints(path, dyeColor))
    }

    /** Picks the default case of `select`/`condition`/`range_dispatch` nodes and returns the model reference and tints. */
    private fun pickModel(node: JsonObject, depth: Int = 0): Pair<String, JsonArray?>? {
        if (depth > 8) return null
        return when (node.string("type")?.removePrefix("minecraft:")) {
            "model" -> node.string("model")?.let { it to (node["tints"] as? JsonArray) }
            "special" -> node.string("base")?.let { it to null }
            "composite" -> (node["models"] as? JsonArray)?.firstNotNullOfOrNull { (it as? JsonObject)?.let { m -> pickModel(m, depth + 1) } }
            "condition" -> (node["on_false"] as? JsonObject)?.let { pickModel(it, depth + 1) }
                ?: (node["on_true"] as? JsonObject)?.let { pickModel(it, depth + 1) }

            "select" -> (node["fallback"] as? JsonObject)?.let { pickModel(it, depth + 1) }
                ?: (node["cases"] as? JsonArray)?.firstNotNullOfOrNull { ((it as? JsonObject)?.get("model") as? JsonObject)?.let { m -> pickModel(m, depth + 1) } }

            "range_dispatch" -> (node["fallback"] as? JsonObject)?.let { pickModel(it, depth + 1) }
                ?: (node["entries"] as? JsonArray)?.firstNotNullOfOrNull { ((it as? JsonObject)?.get("model") as? JsonObject)?.let { m -> pickModel(m, depth + 1) } }

            "bundle/selected_item" -> null
            else -> null
        }
    }

    private fun tints(specs: JsonArray?, dyeColor: Int?): Map<Int, Int> {
        if (specs == null) return emptyMap()
        val result = HashMap<Int, Int>()
        specs.forEachIndexed { index, element ->
            val spec = element as? JsonObject ?: return@forEachIndexed
            val color = when (spec.string("type")?.removePrefix("minecraft:")) {
                "constant" -> spec.int("value")
                "dye" -> dyeColor ?: spec.int("default")
                "potion" -> dyeColor ?: spec.int("default")
                "grass" -> colormap("textures/colormap/grass.png", spec.double("temperature") ?: 0.5, spec.double("downfall") ?: 1.0)
                "foliage" -> colormap("textures/colormap/foliage.png", spec.double("temperature") ?: 0.5, spec.double("downfall") ?: 1.0)
                else -> spec.int("default")
            }
            if (color != null) result[index] = color or 0xFF000000.toInt()
        }
        return result
    }

    /** Before 1.21.4 tints were hard-coded in the game. */
    private fun legacyTints(path: String, dyeColor: Int?): Map<Int, Int> {
        val grass = colormap("textures/colormap/grass.png", 0.5, 1.0)
        val foliage = colormap("textures/colormap/foliage.png", 0.5, 1.0)
        val color = when {
            path.startsWith("leather_") -> dyeColor ?: 0xA06540
            path in setOf("grass_block", "grass", "short_grass", "tall_grass", "fern", "large_fern") -> grass
            path.endsWith("_leaves") && path != "spruce_leaves" && path != "birch_leaves" -> foliage
            path == "spruce_leaves" -> 0x619961
            path == "birch_leaves" -> 0x80A755
            path == "vine" || path == "lily_pad" -> foliage
            path.startsWith("potion") || path.startsWith("splash_potion") || path.startsWith("lingering_potion") -> dyeColor ?: 0x385DC6
            else -> null
        } ?: return emptyMap()
        return mapOf(0 to (color or 0xFF000000.toInt()))
    }

    private fun colormap(path: String, temperature: Double, downfall: Double): Int? {
        val image = assets.image(path) ?: return null
        val t = temperature.coerceIn(0.0, 1.0)
        val d = (downfall.coerceIn(0.0, 1.0)) * t
        val x = ((1.0 - t) * (image.width - 1)).toInt()
        val y = ((1.0 - d) * (image.height - 1)).toInt()
        return image.getRGB(x, y)
    }

    fun loadModel(reference: String): ResolvedModel? {
        val textures = LinkedHashMap<String, String>()
        var elements: List<ModelElement>? = null
        var gui: GuiTransform? = null
        var generated = false
        var entity = false
        var current: String? = reference
        var found = false
        var depth = 0
        while (current != null && depth++ < 16) {
            val normalized = current.removePrefix("minecraft:")
            when (normalized) {
                "builtin/generated" -> {
                    generated = true; break
                }

                "builtin/entity" -> {
                    entity = true; break
                }
            }
            val json = assets.json("models/$normalized.json") ?: break
            found = true
            (json["textures"] as? JsonObject)?.forEach { (name, value) ->
                // Since 26.x a texture can also be an object: {"sprite": "minecraft:block/glass", "force_translucent": true}.
                val texture = (value as? JsonPrimitive)?.contentOrNull
                    ?: ((value as? JsonObject)?.get("sprite") as? JsonPrimitive)?.contentOrNull
                    ?: return@forEach
                textures.putIfAbsent(name, texture)
            }
            if (elements == null) elements = (json["elements"] as? JsonArray)?.mapNotNull { parseElement(it) }
            if (gui == null) {
                gui = ((json["display"] as? JsonObject)?.get("gui") as? JsonObject)?.let(::parseTransform)
            }
            current = json.string("parent")
        }
        if (!found) return null
        return ResolvedModel(textures, elements, gui, generated, entity)
    }

    private fun parseElement(element: JsonElement): ModelElement? {
        val o = element as? JsonObject ?: return null
        val from = o.vector("from") ?: return null
        val to = o.vector("to") ?: return null
        val faces = HashMap<Direction, ModelFace>()
        (o["faces"] as? JsonObject)?.forEach { (name, value) ->
            val direction = Direction.of(name) ?: return@forEach
            val face = value as? JsonObject ?: return@forEach
            faces[direction] = ModelFace(
                uv = (face["uv"] as? JsonArray)?.takeIf { it.size == 4 }?.map { it.jsonPrimitive.doubleOrNull ?: 0.0 }?.toDoubleArray(),
                texture = face.string("texture") ?: return@forEach,
                tintIndex = face.int("tintindex") ?: -1,
                rotation = face.int("rotation") ?: 0,
            )
        }
        val rotation = (o["rotation"] as? JsonObject)?.let { r ->
            val origin = r.vector("origin") ?: doubleArrayOf(8.0, 8.0, 8.0)
            val axis = r.string("axis")?.firstOrNull() ?: return@let null
            ElementRotation(origin, axis, r.double("angle") ?: 0.0)
        }
        return ModelElement(from, to, faces, rotation)
    }

    private fun parseTransform(o: JsonObject) = GuiTransform(
        rotation = o.vector("rotation") ?: doubleArrayOf(0.0, 0.0, 0.0),
        translation = o.vector("translation") ?: doubleArrayOf(0.0, 0.0, 0.0),
        scale = o.vector("scale") ?: doubleArrayOf(1.0, 1.0, 1.0),
    )

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.toLong()?.toInt() }
    private fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.vector(key: String): DoubleArray? =
        (this[key] as? JsonArray)?.takeIf { it.size == 3 }?.map { it.jsonPrimitive.doubleOrNull ?: 0.0 }?.toDoubleArray()
}
