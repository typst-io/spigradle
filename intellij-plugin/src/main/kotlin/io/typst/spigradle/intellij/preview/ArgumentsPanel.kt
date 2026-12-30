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

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeUIHelper
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.tree.TreeUtil
import io.typst.spigradle.intellij.SpigradleBundle.message
import java.awt.BorderLayout
import java.awt.Point
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

/**
 * The values the preview made up for the function, as a tree that is edited like variables in the debugger: Enter, F2 or a
 * double click changes a value, Delete goes back to the made-up one.
 */
class ArgumentsPanel(
    private val onEdit: (path: String, token: String) -> Unit,
    /** Resets one value, or all of them for null. */
    private val onReset: (path: String?) -> Unit,
) : JPanel(BorderLayout()) {
    private val root = DefaultMutableTreeNode()
    private val model = DefaultTreeModel(root)
    private val tree = Tree(model).apply {
        isRootVisible = false
        showsRootHandles = true
        toggleClickCount = 0
        selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        cellRenderer = Renderer()
    }
    private var shown: List<PreviewArgument> = emptyList()

    init {
        val edit = EditAction().apply {
            registerCustomShortcutSet(CustomShortcutSet(KeyEvent.VK_ENTER, KeyEvent.VK_F2), tree)
        }
        val reset = ResetAction().apply { registerCustomShortcutSet(CommonShortcuts.getDelete(), tree) }
        val group = DefaultActionGroup(edit, reset, ResetAllAction())
        val toolbar = ActionManager.getInstance().createActionToolbar("SpigradleViewPreviewArguments", group, true)
        toolbar.targetComponent = tree
        add(JPanel(BorderLayout()).apply {
            border = JBUI.Borders.emptyLeft(8)
            add(JBLabel(message("preview.arguments.title")), BorderLayout.WEST)
            add(toolbar.component, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        add(ScrollPaneFactory.createScrollPane(tree, true), BorderLayout.CENTER)

        TreeUIHelper.getInstance().installTreeSpeedSearch(tree, { path -> path.argument()?.let { "${it.name} ${it.value}" }.orEmpty() }, true)
        PopupHandler.installPopupMenu(tree, DefaultActionGroup(edit, reset), "SpigradleViewPreviewArguments")
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                val path = tree.getPathForLocation(event.x, event.y) ?: return false
                val argument = path.argument() ?: return false
                if (argument.children.isEmpty() && argument.editable) edit(argument, path)
                else if (tree.isExpanded(path)) tree.collapsePath(path)
                else tree.expandPath(path)
                return true
            }
        }.installOn(tree)
        isVisible = false
    }

    /** Must run on the EDT. Keeps the expanded and selected nodes. */
    fun show(arguments: List<PreviewArgument>) {
        if (arguments == shown) return
        shown = arguments
        val expanded = TreeUtil.collectExpandedPaths(tree).mapNotNullTo(HashSet()) { it.argument()?.path }
        val selected = tree.selectionPath?.argument()?.path
        root.removeAllChildren()
        arguments.forEach { root.add(node(it)) }
        model.reload()
        TreeUtil.treeNodeTraverser(root).filter(DefaultMutableTreeNode::class.java).forEach { node ->
            val argument = node.userObject as? PreviewArgument ?: return@forEach
            if (argument.path in expanded) tree.expandPath(TreePath(node.path))
            if (argument.path == selected) tree.selectionPath = TreePath(node.path)
        }
        if (isVisible != arguments.isNotEmpty()) {
            isVisible = arguments.isNotEmpty()
            parent?.revalidate()
        }
    }

    private fun node(argument: PreviewArgument): DefaultMutableTreeNode =
        DefaultMutableTreeNode(argument).apply { argument.children.forEach { add(node(it)) } }

    private fun TreePath.argument(): PreviewArgument? =
        (lastPathComponent as? DefaultMutableTreeNode)?.userObject as? PreviewArgument

    private fun edit(argument: PreviewArgument, path: TreePath) {
        if (argument.choices.isEmpty()) return enterText(argument, path)
        val enter = message("preview.arguments.enter")
        val items = argument.choices.map { PreviewArgument.display(it) } + listOfNotNull(enter.takeIf { argument.text })
        JBPopupFactory.getInstance().createPopupChooserBuilder(items)
            .setTitle(argument.name)
            .setSelectedValue(argument.value, true)
            .setNamerForFiltering { it }
            .setItemChosenCallback { chosen ->
                val index = items.indexOf(chosen)
                if (index < argument.choices.size) onEdit(argument.path, argument.choices[index]) else enterText(argument, path)
            }
            .createPopup()
            .show(below(path))
    }

    private fun enterText(argument: PreviewArgument, path: TreePath) {
        val field = JBTextField(argument.value.takeUnless { it == PreviewArgument.NULL }.orEmpty(), 24)
        field.selectAll()
        val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(field, field)
            .setTitle("${argument.name}: ${argument.type}")
            .setRequestFocus(true)
            .setFocusable(true)
            .createPopup()
        field.addActionListener {
            popup.closeOk(null)
            onEdit(argument.path, PreviewArgument.literal(field.text))
        }
        popup.show(below(path))
    }

    private fun below(path: TreePath): RelativePoint {
        val bounds = tree.getPathBounds(path) ?: return RelativePoint.getCenterOf(tree)
        return RelativePoint(tree, Point(bounds.x, bounds.y + bounds.height))
    }

    private inner class EditAction : DumbAwareAction(
        message("preview.arguments.edit.text"), message("preview.arguments.edit.description"), AllIcons.Actions.Edit,
    ) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = tree.selectionPath?.argument()?.editable == true
        }

        override fun actionPerformed(e: AnActionEvent) {
            val path = tree.selectionPath ?: return
            edit(path.argument() ?: return, path)
        }
    }

    private inner class ResetAction : DumbAwareAction(
        message("preview.arguments.reset.text"), message("preview.arguments.reset.description"), AllIcons.Actions.Rollback,
    ) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = tree.selectionPath?.argument()?.source == PreviewArgument.Source.EDITED
        }

        override fun actionPerformed(e: AnActionEvent) {
            onReset(tree.selectionPath?.argument()?.path ?: return)
        }
    }

    private inner class ResetAllAction : DumbAwareAction(
        message("preview.arguments.reset.all.text"), message("preview.arguments.reset.all.description"), AllIcons.General.Reset,
    ) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = shown.any(::hasEdits)
        }

        override fun actionPerformed(e: AnActionEvent) = onReset(null)

        private fun hasEdits(argument: PreviewArgument): Boolean =
            argument.source == PreviewArgument.Source.EDITED || argument.children.any(::hasEdits)
    }

    private class Renderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
        ) {
            val argument = (value as? DefaultMutableTreeNode)?.userObject as? PreviewArgument ?: return
            append(argument.name)
            if (argument.value.isNotEmpty() || argument.text) {
                append(" = ", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                append(
                    argument.value.ifEmpty { "\"\"" },
                    when (argument.source) {
                        PreviewArgument.Source.EDITED -> SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, UIUtil.getLabelForeground())
                        PreviewArgument.Source.DEFAULT -> SimpleTextAttributes.GRAY_ATTRIBUTES
                        else -> SimpleTextAttributes.REGULAR_ATTRIBUTES
                    },
                )
            }
            if (argument.type.isNotEmpty() && argument.type != argument.value) {
                append("  ${argument.type}", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
            }
            if (argument.source == PreviewArgument.Source.ADJUSTED) {
                append("  ${message("preview.arguments.adjusted")}", SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES)
                toolTipText = message("preview.arguments.adjusted.tooltip")
            }
        }
    }
}
