package com.semanticunderstanding.core.fade

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.project.DumbAware

/**
 * Switches "Fade Unrelated Code" mode on or off in all editors.
 */
class ToggleFadeUnrelatedAction : ToggleAction(), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun isSelected(e: AnActionEvent): Boolean = FadeUnrelatedController.isEnabled()

    override fun setSelected(e: AnActionEvent, state: Boolean) = FadeUnrelatedController.setEnabled(state)
}
