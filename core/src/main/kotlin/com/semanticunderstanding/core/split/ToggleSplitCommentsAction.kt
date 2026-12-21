package com.semanticunderstanding.core.split

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.semanticunderstanding.core.editor.SemanticFoldingController

/**
 * Editor action allowing users to toggle Split-View Line Comments via Find Action
 * or a custom keyboard shortcut.
 */
class ToggleSplitCommentsAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        e.presentation.isEnabledAndVisible = editor != null && SemanticFoldingController.isSupportedEditor(editor)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        SplitCommentController.toggle(editor)
    }
}
