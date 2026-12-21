package com.semanticunderstanding.core.ui

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.JBUI
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.split.SplitCommentController
import java.awt.FlowLayout
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Registers the bottom status bar widget providing "Collapse All", "Expand All",
 * and "Split Comments" actions for semantic blocks in the active editor.
 */
class SemanticFoldStatusBarWidgetFactory : StatusBarWidgetFactory {

    override fun getId(): String = WIDGET_ID

    override fun getDisplayName(): String = "Semantic Block Controls"

    override fun createWidget(project: Project): StatusBarWidget = SemanticFoldStatusBarWidget(project)

    companion object {
        const val WIDGET_ID = "com.semanticunderstanding.SemanticFoldStatusBarWidget"
    }
}

private class SemanticFoldStatusBarWidget(private val project: Project) : CustomStatusBarWidget {

    private val panel = JPanel(FlowLayout(FlowLayout.CENTER, 8, 0)).apply {
        isOpaque = false
        border = JBUI.Borders.empty(0, 6)

        val collapseAllLink = ActionLink("Collapse All") {
            val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return@ActionLink
            SemanticFoldingController.collapseAll(editor)
        }

        val expandAllLink = ActionLink("Expand All") {
            val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return@ActionLink
            SemanticFoldingController.expandAll(editor)
        }

        val splitCommentsLink = ActionLink("Split Comments") {
            val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return@ActionLink
            if (!SemanticFoldingController.isSupportedEditor(editor)) return@ActionLink
            SplitCommentController.toggle(editor)
        }

        add(collapseAllLink)
        add(expandAllLink)
        add(splitCommentsLink)
    }

    override fun ID(): String = SemanticFoldStatusBarWidgetFactory.WIDGET_ID

    override fun getComponent(): JComponent = panel

    override fun install(statusBar: StatusBar) = Unit

    override fun dispose() = Unit
}
