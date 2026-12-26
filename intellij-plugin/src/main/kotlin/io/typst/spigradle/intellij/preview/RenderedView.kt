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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.util.Base64

/** An item in a slot, as reported by the preview runner. */
data class RenderedSlot(
    val slot: Int,
    /** Namespaced item id, e.g. `minecraft:diamond_sword`. */
    val key: String,
    val amount: Int,
    val name: String?,
    val lore: List<String>,
    val glint: Boolean,
    val control: Boolean,
    /** RGB of dyed leather or potions. */
    val color: Int?,
    /** Remaining durability from 0 to 1, or null when undamaged. */
    val durability: Double?,
    val hideTooltip: Boolean,
    val customModelData: Int?,
)

data class RenderedView(
    val title: String,
    val rows: Int,
    val closed: Boolean,
    val slots: List<RenderedSlot>,
    val controlSlots: Set<Int>,
    val messages: List<String>,
    val notes: List<String>,
    val server: String,
)

/** A value the runner made up to call the function; see `Argument` in the runner. */
data class PreviewArgument(
    /** Names the value in `set` commands, e.g. `page`, `this.wallet` or `this.wallet.balance()`. */
    val path: String,
    val name: String,
    val type: String,
    val value: String,
    val source: Source,
    /** Whether any text can be entered. */
    val text: Boolean,
    /** Tokens to choose from. */
    val choices: List<String>,
    val children: List<PreviewArgument>,
) {
    enum class Source { SAMPLE, DEFAULT, ADJUSTED, EDITED }

    val editable: Boolean get() = text || choices.size > 1 || source == Source.EDITED

    companion object {
        const val NULL = "null"

        /** The token of a value written as text; other tokens are `null`, `mock` and `real`. */
        fun literal(text: String): String = "=$text"

        fun display(token: String): String = token.removePrefix("=")
    }
}

sealed interface RunnerEvent {
    val arguments: List<PreviewArgument>

    /** Tokens the user chose, by argument path; null when the runner failed before it read them. */
    val edits: Map<String, String>?

    data class Render(
        val view: RenderedView,
        override val arguments: List<PreviewArgument> = emptyList(),
        override val edits: Map<String, String>? = null,
    ) : RunnerEvent

    data class Error(
        val message: String,
        val trace: String?,
        val notes: List<String> = emptyList(),
        override val arguments: List<PreviewArgument> = emptyList(),
        override val edits: Map<String, String>? = null,
        /** Whether the view shown before the error is still there. */
        val open: Boolean = false,
    ) : RunnerEvent
}

object RunnerProtocol {
    const val PREFIX = "@@SPIGRADLE_PREVIEW@@"
    private val json = Json { ignoreUnknownKeys = true }

    /** Parses a stdout line of the runner, or returns null when it is ordinary output. */
    fun parse(line: String): RunnerEvent? {
        val index = line.indexOf(PREFIX)
        if (index < 0) return null
        val root = json.parseToJsonElement(line.substring(index + PREFIX.length)).jsonObject
        return when (root.string("type")) {
            "render" -> RunnerEvent.Render(parseView(root), parseArguments(root, "arguments"), parseEdits(root))
            "error" -> RunnerEvent.Error(
                message = root.string("message") ?: "Unknown error",
                trace = root.string("trace"),
                notes = root.strings("notes"),
                arguments = parseArguments(root, "arguments"),
                edits = parseEdits(root),
                open = root.bool("open") ?: false,
            )
            else -> null
        }
    }

    private fun parseView(root: JsonObject): RenderedView = RenderedView(
        title = root.string("title").orEmpty(),
        rows = (root.int("rows") ?: 6).coerceIn(1, 6),
        closed = root.bool("closed") ?: false,
        slots = root.array("slots").mapNotNull { (it as? JsonObject)?.let(::parseSlot) },
        controlSlots = root.array("controlSlots").mapNotNull { (it as? JsonPrimitive)?.intOrNull }.toSet(),
        messages = root.strings("messages"),
        notes = root.strings("notes"),
        server = root.string("server").orEmpty(),
    )

    private fun parseSlot(o: JsonObject): RenderedSlot? {
        val slot = o.int("slot") ?: return null
        return RenderedSlot(
            slot = slot,
            key = o.string("key") ?: return null,
            amount = o.int("amount") ?: 1,
            name = o.string("name"),
            lore = o.strings("lore"),
            glint = o.bool("glint") ?: false,
            control = o.bool("control") ?: true,
            color = o.int("color"),
            durability = o.double("durability"),
            hideTooltip = o.bool("hideTooltip") ?: false,
            customModelData = o.int("customModelData"),
        )
    }

    private fun parseEdits(root: JsonObject): Map<String, String>? =
        (root["edits"] as? JsonObject)?.mapNotNull { (path, token) -> (token as? JsonPrimitive)?.contentOrNull?.let { path to it } }?.toMap()

    private fun parseArguments(parent: JsonObject, key: String): List<PreviewArgument> =
        parent.array(key).mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            PreviewArgument(
                path = o.string("path") ?: return@mapNotNull null,
                name = o.string("name").orEmpty(),
                type = o.string("type").orEmpty(),
                value = o.string("value").orEmpty(),
                source = PreviewArgument.Source.entries.find { it.name.equals(o.string("source"), ignoreCase = true) }
                    ?: PreviewArgument.Source.SAMPLE,
                text = o.bool("text") ?: false,
                choices = o.strings("choices"),
                children = parseArguments(o, "children"),
            )
        }

    /** The runner reads names and values in Base64, as they may contain spaces and line breaks. */
    fun encode(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray())

    /** Lines of the runner's `--arguments-file`. */
    fun argumentLines(parameters: List<ViewPreviewTarget.Parameter>, edits: Map<String, String>): List<String> =
        parameters.map { p ->
            listOfNotNull("parameter", encode(p.name), p.nullable.toString(), p.defaultText?.let(::encode)).joinToString(" ")
        } + edits.map { (path, token) -> "set ${encode(path)} ${encode(token)}" }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.array(key: String): JsonArray = this[key] as? JsonArray ?: JsonArray(emptyList())
    private fun JsonObject.strings(key: String): List<String> =
        array(key).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    /** The `spigradleViewPreview` task output. */
    data class ClasspathResult(
        val classpath: List<String>,
        val java: String?,
        /** Mockito's jar, which mocks final classes as a Java agent. */
        val agent: String?,
        val notes: List<String>,
    )

    fun parseClasspath(text: String): ClasspathResult {
        val root = json.parseToJsonElement(text).jsonObject
        return ClasspathResult(
            classpath = root.strings("classpath"),
            java = (root["java"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
            agent = (root["agent"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
            notes = root.strings("notes"),
        )
    }
}
