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

import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.util.ClassUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase
import io.typst.spigradle.intellij.preview.ViewLibraryDetector
import io.typst.spigradle.intellij.preview.ViewPreviewTarget
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.toUElementOfType

class ViewPreviewLineMarkerTest : LightJavaCodeInsightFixtureTestCase() {
    private fun methods(): List<UMethod> =
        PsiTreeUtil.findChildrenOfType(myFixture.file, PsiNameIdentifierOwner::class.java).mapNotNull { it.toUElementOfType<UMethod>() }

    private fun addViewLibrary() {
        myFixture.addClass("package io.typst.view; public final class ChestView<I, P> { }")
        myFixture.addClass("package io.typst.view.page; public class PageViewLayout<I, P> { }")
    }

    fun `test gutter icon on functions returning a view`() {
        addViewLibrary()
        myFixture.configureByText(
            "Menus.java",
            """
            import io.typst.view.ChestView;
            import io.typst.view.page.PageViewLayout;

            public class Menus {
                public static ChestView<String, Object> main() { return null; }
                public ChestView<String, Object> instance() { return null; }
                public static PageViewLayout<String, Object> pages() { return null; }
                public static ChestView<String, Object> withArgument(int page) { return null; }
                public static String notAView() { return null; }
            }
            """.trimIndent()
        )
        assertTrue("library detected", ViewLibraryDetector.getInstance(project).isPresent())
        val previewable = methods().filter { ViewPreviewTarget.isPreviewable(it) }.map { it.name }
        assertEquals(listOf("main", "instance", "pages", "withArgument"), previewable)
        val tooltip = SpigradleBundle.message("preview.gutter.tooltip")
        val gutters = myFixture.findAllGutters()
        val marked = gutters.filter { it.tooltipText == tooltip }
        assertEquals(gutters.joinToString { it.tooltipText.toString() }, 4, marked.size)
    }

    fun `test parameters of java functions`() {
        addViewLibrary()
        myFixture.addClass("package org.jetbrains.annotations; public @interface Nullable { }")
        myFixture.addClass("package shop; public class Query { public enum Order { NEW } }")
        myFixture.configureByText(
            "Menus.java",
            """
            import io.typst.view.ChestView;
            import org.jetbrains.annotations.Nullable;

            public class Menus {
                public ChestView<String, Object> view(int page, @Nullable shop.Query.Order order) { return null; }
            }
            """.trimIndent()
        )
        val method = methods().single()
        assertEquals(
            listOf(ViewPreviewTarget.Parameter("page", false, null), ViewPreviewTarget.Parameter("order", true, null)),
            ViewPreviewTarget.parametersOf(method),
        )
        assertEquals("(ILshop/Query\$Order;)Lio/typst/view/ChestView;", ClassUtil.getAsmMethodSignature(method.javaPsi))
    }

    fun `test parameters of private kotlin functions`() {
        addViewLibrary()
        myFixture.configureByText(
            "Menus.kt",
            """
            import io.typst.view.ChestView

            enum class Tab { SELL, BUY }

            class Menus(private val name: String) {
                private fun view(
                    tab: Tab, query: String?, page: Int = 1, title: (Int) -> String? = { null }, onClose: (() -> Unit)?,
                ): ChestView<String, Any>? = null
            }
            """.trimIndent()
        )
        val method = methods().single { it.name == "view" }
        assertTrue(ViewPreviewTarget.isPreviewable(method))
        assertEquals(
            listOf(
                ViewPreviewTarget.Parameter("tab", false, null),
                ViewPreviewTarget.Parameter("query", true, null),
                ViewPreviewTarget.Parameter("page", false, "1"),
                ViewPreviewTarget.Parameter("title", false, "{ null }"),
                ViewPreviewTarget.Parameter("onClose", true, null),
            ),
            ViewPreviewTarget.parametersOf(method),
        )
    }

    fun `test no gutter icon without the library`() {
        myFixture.addClass("package other; public final class ChestView { }")
        myFixture.configureByText(
            "Menus.java",
            """
            import other.ChestView;

            public class Menus {
                public static ChestView main() { return null; }
            }
            """.trimIndent()
        )
        assertFalse(ViewLibraryDetector.getInstance(project).isPresent())
        val tooltip = SpigradleBundle.message("preview.gutter.tooltip")
        assertTrue(myFixture.findAllGutters().none { it.tooltipText == tooltip })
    }
}
