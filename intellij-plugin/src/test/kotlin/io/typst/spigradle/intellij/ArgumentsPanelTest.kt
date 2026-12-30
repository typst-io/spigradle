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

import com.intellij.testFramework.LightPlatform4TestCase
import com.intellij.util.ui.UIUtil
import io.typst.spigradle.intellij.preview.ArgumentsPanel
import io.typst.spigradle.intellij.preview.PreviewArgument
import org.junit.Test
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode

class ArgumentsPanelTest : LightPlatform4TestCase() {
    private fun argument(path: String, value: String, vararg children: PreviewArgument) = PreviewArgument(
        path, path.substringAfterLast('.'), "String", value, PreviewArgument.Source.SAMPLE, true, emptyList(), children.toList(),
    )

    private fun rows(tree: JTree): List<String> = (0 until tree.rowCount).map { row ->
        val argument = (tree.getPathForRow(row).lastPathComponent as DefaultMutableTreeNode).userObject as PreviewArgument
        "${argument.path}=${argument.value}"
    }

    @Test
    fun `expanded values stay expanded when the view opens again`() {
        val panel = ArgumentsPanel({ _, _ -> }, {})
        assertFalse("nothing to show yet", panel.isVisible)

        panel.show(listOf(argument("page", "1"), argument("this", "Menu", argument("this.wallet", "mock"))))
        assertTrue(panel.isVisible)
        val tree = UIUtil.findComponentOfType(panel, JTree::class.java)!!
        assertEquals(listOf("page=1", "this=Menu"), rows(tree))

        tree.expandRow(1)
        tree.setSelectionRow(2)
        panel.show(
            listOf(argument("page", "2"), argument("this", "Menu", argument("this.wallet", "mock", argument("this.wallet.balance()", "1")))),
        )
        assertEquals(listOf("page=2", "this=Menu", "this.wallet=mock"), rows(tree))
        assertEquals(2, tree.leadSelectionRow)

        panel.show(emptyList())
        assertFalse(panel.isVisible)
    }
}
