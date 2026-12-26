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
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBLoadingPanel
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.typst.spigradle.intellij.SpigradleBundle.message
import io.typst.spigradle.intellij.preview.render.McText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import java.awt.GridBagLayout
import javax.swing.DefaultListModel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.SwingConstants

class ViewPreviewToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = ViewPreviewPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, null, false)
        content.setDisposer(panel)
        toolWindow.contentManager.addContent(content)
    }

    /** [ViewLibraryDetector] makes it available once the project depends on typst-io/view. */
    override fun shouldBeAvailable(project: Project): Boolean = false

    companion object {
        const val ID = "Bukkit View"
    }
}

class ViewPreviewPanel(private val project: Project) : SimpleToolWindowPanel(true, true), Disposable {
    private val service = ViewPreviewService.getInstance(project)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)

    private val cards = CardLayout()
    private val center = JPanel(cards)

    private val emptyPanel = JBPanelWithEmptyText().apply {
        emptyText.text = message("preview.empty.title")
        emptyText.appendSecondaryText(message("preview.empty.hint"), SimpleTextAttributes.GRAYED_ATTRIBUTES, null)
    }
    private val loadingPanel = JBLoadingPanel(BorderLayout(), this)
    private val chest = ChestViewPanel { slot, click -> service.click(slot, click) }
    private val viewPanel = JPanel(GridBagLayout()).apply {
        isOpaque = false
        add(chest)
    }
    private val errorTitle = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        isOpaque = false
        foreground = JBColor.RED
        border = JBUI.Borders.empty(8)
    }
    private val errorDetails = JBTextArea().apply {
        isEditable = false
        font = UIUtil.getLabelFont().deriveFont(UIUtil.getFontSize(UIUtil.FontSize.SMALL))
        border = JBUI.Borders.empty(8)
    }
    private val errorPanel = JPanel(BorderLayout()).apply {
        add(errorTitle, BorderLayout.NORTH)
        add(ScrollPaneFactory.createScrollPane(errorDetails, true), BorderLayout.CENTER)
        add(JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(ActionLink(message("preview.action.rerun")) { service.rerun() })
        }, BorderLayout.SOUTH)
    }

    private val status = com.intellij.ui.components.JBLabel().apply {
        border = JBUI.Borders.empty(0, 6)
        foreground = UIUtil.getContextHelpForeground()
        horizontalAlignment = SwingConstants.LEFT
    }

    private val logModel = DefaultListModel<ViewPreviewService.LogLine>()
    private val logList = JBList(logModel).apply {
        cellRenderer = LogRenderer()
        emptyText.text = message("preview.log.empty")
    }
    private var shownLog: List<ViewPreviewService.LogLine> = emptyList()
    private val arguments = ArgumentsPanel(service::setArgument, service::resetArgument)

    init {
        center.add(emptyPanel, CARD_EMPTY)
        center.add(loadingPanel, CARD_LOADING)
        center.add(JBScrollPane(viewPanel).apply { border = JBUI.Borders.empty() }, CARD_VIEW)
        center.add(errorPanel, CARD_ERROR)

        val splitter = OnePixelSplitter(true, "Spigradle.ViewPreview.Splitter", 0.72f).apply {
            firstComponent = center
            // The arguments hide themselves for functions that need none.
            secondComponent = OnePixelSplitter(true, "Spigradle.ViewPreview.Arguments.Splitter", 0.6f).apply {
                firstComponent = arguments
                secondComponent = ScrollPaneFactory.createScrollPane(logList, true)
            }
        }
        setContent(splitter)

        val group = DefaultActionGroup().apply {
            val manager = ActionManager.getInstance()
            add(manager.getAction("Spigradle.RerunViewPreview"))
            add(manager.getAction("Spigradle.StopViewPreview"))
            add(manager.getAction("Spigradle.ReopenViewPreview"))
            add(CloseViewAction())
            addSeparator()
            add(manager.getAction("Spigradle.ViewPreviewSettings"))
        }
        val toolbar = ActionManager.getInstance().createActionToolbar("SpigradleViewPreview", group, true)
        toolbar.targetComponent = this
        this.toolbar = JPanel(BorderLayout()).apply {
            add(toolbar.component, BorderLayout.WEST)
            add(status, BorderLayout.CENTER)
        }

        scope.launch {
            service.state.collect { update(it) }
        }
        chest.guiScale = ViewPreviewSettings.getInstance().state.scale
        val connection = com.intellij.openapi.application.ApplicationManager.getApplication().messageBus.connect(this)
        connection.subscribe(ViewPreviewSettings.TOPIC, ViewPreviewSettings.Listener {
            chest.guiScale = ViewPreviewSettings.getInstance().state.scale
        })
    }

    private fun update(state: ViewPreviewService.State) {
        status.text = statusText(state)
        chest.busy = state.busy
        when {
            state.view != null && state.phase != ViewPreviewService.Phase.BUILDING && state.phase != ViewPreviewService.Phase.STARTING -> {
                chest.show(state.view, state.assets)
                cards.show(center, CARD_VIEW)
            }

            state.phase == ViewPreviewService.Phase.BUILDING || state.phase == ViewPreviewService.Phase.STARTING -> {
                loadingPanel.setLoadingText(
                    if (state.phase == ViewPreviewService.Phase.BUILDING) message("preview.loading.build")
                    else message("preview.loading.start")
                )
                loadingPanel.startLoading()
                cards.show(center, CARD_LOADING)
            }

            state.phase == ViewPreviewService.Phase.FAILED -> {
                errorTitle.text = state.error ?: message("preview.error.unknown")
                errorDetails.text = state.errorDetails.orEmpty()
                errorDetails.caretPosition = 0
                cards.show(center, CARD_ERROR)
            }

            else -> cards.show(center, CARD_EMPTY)
        }
        if (state.phase != ViewPreviewService.Phase.BUILDING && state.phase != ViewPreviewService.Phase.STARTING) {
            loadingPanel.stopLoading()
        }
        arguments.show(state.arguments)
        updateLog(state.log)
    }

    private fun updateLog(log: List<ViewPreviewService.LogLine>) {
        if (log === shownLog) return
        val appended = log.size >= shownLog.size && log.subList(0, shownLog.size) == shownLog
        if (!appended) logModel.clear()
        for (i in (if (appended) shownLog.size else 0) until log.size) logModel.addElement(log[i])
        shownLog = log
        if (logModel.size() > 0) logList.ensureIndexIsVisible(logModel.size() - 1)
    }

    private fun statusText(state: ViewPreviewService.State): String {
        val target = state.target?.displayName ?: return ""
        val phase = when (state.phase) {
            ViewPreviewService.Phase.IDLE -> ""
            ViewPreviewService.Phase.BUILDING -> message("preview.status.building")
            ViewPreviewService.Phase.STARTING -> message("preview.status.starting")
            ViewPreviewService.Phase.RUNNING -> state.view?.server?.takeIf { it.isNotEmpty() } ?: message("preview.status.running")
            ViewPreviewService.Phase.FAILED -> message("preview.status.failed")
            ViewPreviewService.Phase.STOPPED -> message("preview.status.stopped")
        }
        val extra = listOfNotNull(
            phase.takeIf { it.isNotEmpty() },
            state.assets?.version?.let { message("preview.status.textures", it) },
            state.assetStatus,
        )
        return (listOf(target) + extra).joinToString(" · ")
    }

    override fun dispose() {
        scope.cancel()
    }

    private inner class CloseViewAction : com.intellij.openapi.project.DumbAwareAction(
        message("preview.action.close.text"), message("preview.action.close.description"), AllIcons.Actions.Cancel,
    ) {
        override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT

        override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) {
            val state = service.state.value
            e.presentation.isEnabled = state.phase == ViewPreviewService.Phase.RUNNING && state.view?.closed == false
        }

        override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) = service.closeView()
    }

    private class LogRenderer : ColoredListCellRenderer<ViewPreviewService.LogLine>() {
        override fun customizeCellRenderer(
            list: JList<out ViewPreviewService.LogLine>, value: ViewPreviewService.LogLine?, index: Int,
            selected: Boolean, hasFocus: Boolean,
        ) {
            value ?: return
            when (value.kind) {
                ViewPreviewService.LogLine.Kind.CHAT -> {
                    icon = AllIcons.General.Balloon
                    for (run in McText.parse(value.text, JBColor.foreground())) {
                        val style = (if (run.bold) SimpleTextAttributes.STYLE_BOLD else 0) or
                            (if (run.italic) SimpleTextAttributes.STYLE_ITALIC else 0) or
                            (if (run.underlined) SimpleTextAttributes.STYLE_UNDERLINE else 0) or
                            (if (run.strikethrough) SimpleTextAttributes.STYLE_STRIKEOUT else 0)
                        append(run.text, SimpleTextAttributes(style, readable(run.color)))
                    }
                }

                ViewPreviewService.LogLine.Kind.NOTE -> {
                    icon = AllIcons.General.Information
                    append(value.text, SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }

                ViewPreviewService.LogLine.Kind.OUTPUT -> append(value.text, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                ViewPreviewService.LogLine.Kind.ERROR -> {
                    icon = AllIcons.General.Error
                    append(value.text, SimpleTextAttributes.ERROR_ATTRIBUTES)
                }
            }
        }

        /** Chat colors are made for a dark background; keep white and black text legible in either theme. */
        private fun readable(color: java.awt.Color): java.awt.Color {
            val brightness = (color.red * 299 + color.green * 587 + color.blue * 114) / 1000
            return when {
                JBColor.isBright() && brightness > 200 -> JBColor.foreground()
                !JBColor.isBright() && brightness < 50 -> JBColor.foreground()
                else -> color
            }
        }
    }

    companion object {
        private const val CARD_EMPTY = "empty"
        private const val CARD_LOADING = "loading"
        private const val CARD_VIEW = "view"
        private const val CARD_ERROR = "error"
    }
}
