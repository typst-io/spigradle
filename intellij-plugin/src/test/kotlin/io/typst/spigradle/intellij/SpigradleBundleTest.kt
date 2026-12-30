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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The message bundle has each key once, and every key the code asks for. */
class SpigradleBundleTest {
    private val bundle = File("src/main/resources/messages/SpigradleBundle.properties")

    private val keys: List<String> = bundle.readLines(Charsets.UTF_8)
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }
        .map { it.substringBefore('=').trim() }

    @Test
    fun `no key is defined twice`() {
        val duplicates = keys.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        assertEquals("Defined more than once: $duplicates", emptySet<String>(), duplicates)
    }

    @Test
    fun `every key used in code exists`() {
        val used = sortedSetOf<String>()
        val call = Regex("""message\(\s*"([^"]+)"""")
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.forEach { file ->
            call.findAll(file.readText()).forEach { used += it.groupValues[1] }
        }
        val xmlKey = Regex("""\bkey="([^"]+)"""")
        File("src/main/resources/META-INF").walkTopDown().filter { it.extension == "xml" }.forEach { file ->
            xmlKey.findAll(file.readText()).forEach { used += it.groupValues[1] }
        }
        assertTrue("Found no keys; did the patterns break?", used.size > 20)
        val missing = used - keys.toSet()
        assertEquals("Missing from ${bundle.name}: $missing", emptySet<String>(), missing)
    }
}
