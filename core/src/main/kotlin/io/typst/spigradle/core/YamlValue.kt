/*
 * Copyright (c) 2025 Spigradle contributors.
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

package io.typst.spigradle.core

import com.google.gson.GsonBuilder
import com.google.gson.Strictness
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings

// numbers get the same types as in YAML
private val gson = GsonBuilder()
    .setStrictness(Strictness.STRICT)
    .setObjectToNumberStrategy { reader ->
        val text = reader.nextString()
        text.toIntOrNull() ?: text.toLongOrNull() ?: text.toDouble()
    }
    .serializeNulls()
    .disableHtmlEscaping()
    .create()

internal fun toJson(value: Any?): String = gson.toJson(value)

/**
 * A value of a YAML or a JSON document. Whatever isn't there is a value of null.
 */
data class YamlValue(val value: Any?) {
    fun get(key: String): YamlValue {
        if (value is Map<*, *>) {
            val theValue = value[key]
            return theValue as? YamlValue ?: YamlValue(theValue)
        }
        return YamlValue(null)
    }

    fun asList(): List<YamlValue>? {
        return if (value is List<*>) {
            return value.map { YamlValue(it) }
        } else null
    }

    fun asMap(): Map<String, YamlValue>? {
        return if (value is Map<*, *>) {
            value.entries.associate {
                it.key.toString() to YamlValue(it.value)
            }
        } else null
    }

    companion object {
        fun parse(xs: String): YamlValue {
            val loadSettings = LoadSettings.builder()
                .build()
            val load = Load(loadSettings)
            return YamlValue(load.loadFromString(xs))
        }

        /**
         * Parses JSON.
         *
         * JSON is also YAML, but [parse] limits the size of the document and accepts text that isn't JSON, such as
         * an error page.
         *
         * @throws RuntimeException if [xs] is empty or isn't JSON
         */
        fun parseJson(xs: String): YamlValue {
            require(xs.isNotBlank()) { "The JSON is empty" }
            return YamlValue(gson.fromJson(xs, Any::class.java))
        }
    }
}

internal fun YamlValue.string(key: String): String =
    get(key).value?.toString() ?: throw IllegalStateException("Missing '$key' in $value")

internal fun YamlValue.strings(key: String): List<String> =
    get(key).asList().orEmpty().map { it.value.toString() }
