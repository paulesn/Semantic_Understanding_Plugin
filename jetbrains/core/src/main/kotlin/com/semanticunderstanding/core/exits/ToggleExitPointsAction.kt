package com.semanticunderstanding.core.exits

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.project.DumbAware

/**
 * Shows or hides the exit-point gutter markers in all editors.
 */
class ToggleExitPointsAction : ToggleAction(), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun isSelected(e: AnActionEvent): Boolean = ExitPointController.isEnabled()

    override fun setSelected(e: AnActionEvent, state: Boolean) = ExitPointController.setEnabled(state)
}
