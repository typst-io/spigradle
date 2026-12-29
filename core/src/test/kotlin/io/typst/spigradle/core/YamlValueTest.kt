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

package io.typst.spigradle.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class YamlValueTest {
    @Test
    fun `json is parsed into the same values as yaml`() {
        val json = """{"a": [1, 99999999999, true, null, "\ud55c/\n"], "b": {"c": {}}}"""

        assertEquals(YamlValue.parse(json), YamlValue.parseJson(json))
    }

    @Test
    fun `json can be larger than the limit of yaml`() {
        val json = (1..400_000).joinToString(",", "[", "]") { "\"item-$it\"" }

        assertFailsWith<RuntimeException> { YamlValue.parse(json) }
        assertEquals(400_000, YamlValue.parseJson(json).asList()?.size)
    }

    @Test
    fun `text that isn't json is refused`() {
        listOf("", "<html>busy</html>", "a: 1", """{"a": 1""").forEach {
            assertFailsWith<RuntimeException>(it) { YamlValue.parseJson(it) }
        }
    }
}
