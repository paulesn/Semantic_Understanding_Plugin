package com.semanticunderstanding.core.editor

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware

/** Changes which blocks of the active editor are cards. Not available where there cannot be any. */
abstract class CardsAction : AnAction(), DumbAware {

    /** Performs the action on [editor]. */
    protected abstract fun perform(editor: Editor)

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        e.presentation.isEnabledAndVisible = editor != null && SemanticFoldingController.canHaveCards(editor)
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.getData(CommonDataKeys.EDITOR)?.let(::perform)
    }
}

/** Collapses all semantic blocks into their summary cards. */
class CollapseAllBlocksAction : CardsAction() {
    override fun perform(editor: Editor) = SemanticFoldingController.collapseAll(editor)
}

/** Expands all semantic cards. */
class ExpandAllBlocksAction : CardsAction() {
    override fun perform(editor: Editor) = SemanticFoldingController.expandAll(editor)
}
