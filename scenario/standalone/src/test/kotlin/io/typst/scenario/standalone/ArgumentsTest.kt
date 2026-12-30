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

package io.typst.scenario.standalone

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ArgumentsTest {
    private fun parse(vararg args: String): Arguments = Arguments.parse(args.toList())

    @Test
    fun `everything has a default`() {
        assertEquals(Arguments(null, emptyList(), "26.1.2", isHidden = true), parse())
        assertEquals(Arguments("Shop.java"), parse("Shop.java"))
        assertEquals(Arguments("-"), parse("-"))
    }

    @Test
    fun `options are read wherever they are`() {
        val expected = Arguments("Shop.java", listOf("build/libs/Shop.jar", "../a,b.jar"), "26.2", isHidden = false)
        assertEquals(
            expected,
            parse("--plugin", "build/libs/Shop.jar", "--plugin", "../a,b.jar", "--minecraft", "26.2", "--window", "Shop.java")
        )
        assertEquals(
            expected,
            parse("--plugin=build/libs/Shop.jar", "Shop.java", "--minecraft=26.2", "--window", "--plugin=../a,b.jar")
        )
    }

    @Test
    fun `mistakes are told instead of ignored`() {
        fun failure(vararg args: String) = assertFailsWith<SetupException> { parse(*args) }.message.orEmpty()
        assertContains(failure("--plugins", "a.jar"), "Unknown option --plugins\n\nUsage:")
        assertContains(failure("-window"), "Unknown option -window")
        assertContains(failure("--window=false"), "--window has no value")
        for (args in listOf(listOf("--plugin"), listOf("--plugin="), listOf("--plugin", ""), listOf("--plugin", "--window"))) {
            assertContains(failure(*args.toTypedArray()), "--plugin needs a value")
        }
        assertContains(failure("--plugin", "a.jar", "b.jar", "Shop.java"), "there are: b.jar, Shop.java. Several plugins need a --plugin each")
        assertContains(failure("--minecraft", "1.21.8"), "Minecraft 26.1 or higher is needed, but --minecraft is 1.21.8")
    }

    @Test
    fun `command can be run again`() {
        assertEquals("java -jar scenario.jar", Arguments().toCommand())
        assertEquals("java -jar scenario.jar -", Arguments("-").toCommand())
        assertEquals(
            "java -jar scenario.jar --plugin build/libs/Shop.jar --plugin \"C:\\my libs\\a,b.jar\" --minecraft 26.2 --window Shop.java",
            Arguments("Shop.java", listOf("build/libs/Shop.jar", "C:\\my libs\\a,b.jar"), "26.2", isHidden = false).toCommand()
        )
    }
}
