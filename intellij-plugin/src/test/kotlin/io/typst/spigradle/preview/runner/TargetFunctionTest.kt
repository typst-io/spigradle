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

package io.typst.spigradle.preview.runner

import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URL
import java.net.URLClassLoader
import java.net.URLDecoder

/** How the preview makes up arguments, without a server. */
class TargetFunctionTest {
    private val contextLoader = Thread.currentThread().contextClassLoader

    /** As in `PreviewMain`; Mockito finds its plugins through it. */
    @Before
    fun setContextLoader() {
        Thread.currentThread().contextClassLoader = loader
    }

    @After
    fun restoreContextLoader() {
        Thread.currentThread().contextClassLoader = contextLoader
    }

    private fun target(owner: Class<*>, method: String, vararg parameters: TargetFunction.ParameterInfo, descriptor: String? = null) =
        TargetFunction(Environment(loader, null, null, null), owner.name, method, descriptor, parameters.toList())

    private fun parameter(name: String, nullable: Boolean = false, default: String? = null) =
        TargetFunction.ParameterInfo(name, nullable, default)

    private fun TargetFunction.title(): String = call(false).title()

    private fun TargetFunction.Attempt.title(): String {
        failure?.let { throw AssertionError("The view did not open; notes: $notes", it) }
        return result.javaClass.getMethod("getTitle").invoke(result) as String
    }

    private fun TargetFunction.Attempt.argument(path: String): Argument {
        val all = ArrayList<Argument>()
        arguments.collect(all)
        return all.first { it.path == path }
    }

    @Test
    fun `private function of a class with services`() {
        val attempt = target(ShopMenu::class.java, "view", parameter("tab"), parameter("page")).call(false)
        assertNull(attempt.failure)
        // Real code with the author's defaults where there is some, made-up values where there is not.
        assertEquals("Shop 1 SELL 1 currency null", attempt.title())
        assertEquals("mock", attempt.argument("this.wallet").value)
        assertEquals("1", attempt.argument("this.wallet.balance()").value)
        assertEquals(listOf("=SELL", "=BUY"), attempt.argument("tab").choices)
    }

    @Test
    fun `edits reach parameters, mocks and defaults`() {
        val target = target(ShopMenu::class.java, "view", parameter("tab"), parameter("page"))
        target.edits["tab"] = "=BUY"
        target.edits["page"] = "=3"
        target.edits["this.wallet.balance()"] = "=500"
        target.edits["this.messages.config().title"] = "=Store"
        val attempt = target.call(false)
        assertEquals("Store 3 BUY 500 currency null", attempt.title())
        assertEquals(Argument.EDITED, attempt.argument("tab").source)
    }

    @Test
    fun `a service that throws becomes a mock`() {
        val attempt = target(ShopMenu::class.java, "offers").call(false)
        assertEquals("3 offers", attempt.title())
        assertTrue(attempt.notes.toString(), attempt.notes.any { it.startsWith("Repository is a mock") })
    }

    @Test
    fun `a default of null is replaced when the function needs a value`() {
        val attempt = target(ShopMenu::class.java, "vault").call(false)
        assertEquals("keys 1", attempt.title())
        assertTrue(attempt.notes.toString(), attempt.notes.any { it.startsWith("this.vault = real") })
    }

    @Test
    fun `values the function rejects are replaced`() {
        val target = target(
            Menus::class.java, "sized", parameter("title"), parameter("size"), parameter("items"),
            parameter("suffix", default = "\"!\""), parameter("onClick", default = "{}"),
        )
        val attempt = target.call(false)
        assertEquals("title 27 3!", attempt.title())
        assertEquals(Argument.ADJUSTED, attempt.argument("size").source)
        assertEquals(Argument.DEFAULT, attempt.argument("suffix").source)
        assertTrue(attempt.notes.toString(), attempt.notes.any { it.startsWith("size = 27") })

        target.edits["suffix"] = "=?"
        assertEquals("title 27 3?", target.title())
    }

    @Test
    fun `values are replaced one after another`() {
        assertEquals("9 x 6", target(Menus::class.java, "two", parameter("width"), parameter("height")).title())
    }

    @Test
    fun `an edited value is never adjusted`() {
        val target = target(Menus::class.java, "sized", parameter("title"), parameter("size"), parameter("items"), parameter("suffix"), parameter("onClick"))
        target.edits["size"] = "=10"
        val attempt = target.call(false)
        assertTrue(attempt.failure is IllegalArgumentException)
        assertEquals("10", attempt.argument("size").value)
    }

    @Test
    fun `the first failure is reported when nothing helps`() {
        val attempt = target(Menus::class.java, "failing", parameter("page")).call(false)
        assertEquals("always 1", attempt.failure.message)
        assertEquals("1", attempt.argument("page").value)
    }

    @Test
    fun `nullable parameters start as null`() {
        val target = target(Menus::class.java, "nullable", parameter("id", nullable = true))
        assertEquals("id=null", target.title())
        target.edits["id"] = "=null"
        assertEquals("id=null", target.title())
        target.edits["id"] = "=forest"
        assertEquals("id=forest", target.title())
        assertTrue(Argument.NULL in target.call(false).argument("id").choices)
    }

    @Test
    fun `value classes that check their arguments`() = assertEquals("true", target(Menus::class.java, "ranged", parameter("range")).title())

    @Test
    fun `sealed types offer their subclasses`() {
        val target = target(Menus::class.java, "target", parameter("target"))
        val first = target.call(false)
        assertEquals(setOf("=PlayerTarget", "=LandTarget"), first.argument("target").choices.toSet())
        target.edits["target"] = "=LandTarget"
        target.edits["target.land"] = "=Spawn"
        assertEquals("LandTarget(land=Spawn)", target.title())
    }

    @Test
    fun `elements of a collection differ`() {
        val target = target(Menus::class.java, "offers", parameter("offers"))
        assertEquals("DIAMOND, EMERALD, GOLD_INGOT", target.title())
        target.edits["offers"] = "=1"
        target.edits["offers[0].material"] = "=STONE"
        assertEquals("STONE", target.title())
    }

    @Test
    fun `types that contain themselves end`() {
        assertEquals("0", target(Menus::class.java, "tree", parameter("folder")).title())
        assertNotNull(target(CyclicMenu::class.java, "view").title())
    }

    @Test
    fun `futures are complete`() = assertEquals("3", target(Menus::class.java, "future", parameter("offers")).title())

    @Test
    fun `edits below default arguments keep the others`() {
        val target = target(Menus::class.java, "config", parameter("config"))
        assertEquals("Shop|6|Next|[1, 2]", target.title())
        target.edits["config.button.label"] = "=Back"
        target.edits["config.button.slots[1]"] = "=8"
        assertEquals("Shop|6|Back|[1, 8]", target.title())
    }

    @Test
    fun `descriptors pick the overload`() {
        val view = "Lio/typst/view/ChestView;"
        assertEquals("int", target(Menus::class.java, "overloaded", parameter("page"), descriptor = "(I)$view").title())
        assertEquals("tab", target(Menus::class.java, "overloaded", parameter("tab"), descriptor = "(Lio/typst/spigradle/preview/runner/Tab;)$view").title())
    }

    @Test
    fun `extension functions with default arguments`() {
        val owner = Class.forName("io.typst.spigradle.preview.runner.SampleMenusKt")
        val target = target(owner, "extended", parameter("\$this\$extended"), parameter("page", default = "7"))
        assertEquals("receiver 7", target.title())
        target.edits["page"] = "=2"
        assertEquals("receiver 2", target.title())
    }

    @Test
    fun `invalid edits fail or are dropped`() {
        val target = target(Menus::class.java, "failing", parameter("page"))
        target.edits["page"] = "=abc"
        assertEquals("page: \"abc\" is not a valid int", target.call(false).failure.message)
        val dropped = target.call(true)
        assertTrue(target.edits.isEmpty())
        assertEquals("always 1", dropped.failure.message)
    }

    companion object {
        /** Like the runner's: the test's class loader does not tell where classes come from. */
        private val loader = URLClassLoader(
            listOf("io.typst.view.ChestView", "kotlin.Unit", "org.mockito.Mockito", "net.bytebuddy.ByteBuddy", "net.bytebuddy.agent.ByteBuddyAgent")
                .map(::location).distinct().toTypedArray(),
            ClassLoader.getPlatformClassLoader(),
        )

        private fun location(className: String): URL {
            val path = className.replace('.', '/') + ".class"
            val url = requireNotNull(TargetFunctionTest::class.java.classLoader.getResource(path)) { "$className is not on the test classpath" }
            // IntelliJ's class loader writes file URLs with a varying number of slashes.
            val file = url.toString().removePrefix("jar:").removePrefix("file:").removeSuffix(path).removeSuffix("!/")
            return File(URLDecoder.decode(file, Charsets.UTF_8).replace(Regex("^/+(?=[A-Za-z]:|/)"), "")).toURI().toURL()
        }

        @AfterClass
        @JvmStatic
        fun close() = loader.close()
    }
}
