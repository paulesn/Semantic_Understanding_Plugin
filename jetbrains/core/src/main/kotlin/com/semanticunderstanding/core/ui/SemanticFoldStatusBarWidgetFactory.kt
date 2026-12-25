package com.semanticunderstanding.core.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.JBUI
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.exits.ComprehensionAidsListener
import com.semanticunderstanding.core.exits.ExitPointController
import com.semanticunderstanding.core.fade.FadeUnrelatedController
import com.semanticunderstanding.core.split.SplitCommentController
import java.awt.FlowLayout
import java.awt.Font
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Registers the bottom status bar widget providing "Collapse All", "Expand All", and "Split Comments" actions for
 * semantic blocks in the active editor, plus the "Exit Points" and "Fade" mode toggles.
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

    private val exitPointsToggle = ToggleLink(
        name = "Exit Points",
        description = "Gutter markers for early exits",
        isOn = ExitPointController::isEnabled,
        setOn = ExitPointController::setEnabled,
    )

    private val fadeToggle = ToggleLink(
        name = "Fade",
        description = "Fade code unrelated to the symbol or block at the caret or mouse pointer",
        isOn = FadeUnrelatedController::isEnabled,
        setOn = FadeUnrelatedController::setEnabled,
    )

    private val panel = JPanel(FlowLayout(FlowLayout.CENTER, 8, 0)).apply {
        isOpaque = false
        border = JBUI.Borders.empty(0, 6)

        add(editorLink("Collapse All", SemanticFoldingController::collapseAll))
        add(editorLink("Expand All", SemanticFoldingController::expandAll))
        add(editorLink("Split Comments", SplitCommentController::toggle))
        add(exitPointsToggle)
        add(fadeToggle)
    }

    init {
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(
            ComprehensionAidsListener.TOPIC,
            ComprehensionAidsListener {
                exitPointsToggle.update()
                fadeToggle.update()
            },
        )
    }

    private fun editorLink(text: String, action: (Editor) -> Unit): ActionLink = ActionLink(text) {
        FileEditorManager.getInstance(project).selectedTextEditor?.let(action)
    }

    override fun ID(): String = SemanticFoldStatusBarWidgetFactory.WIDGET_ID

    override fun getComponent(): JComponent = panel

    override fun install(statusBar: StatusBar) = Unit

    override fun dispose() = Unit
}

/** Link switching a mode on and off; while on, it is bold and marked with a bullet. */
private class ToggleLink(
    private val name: String,
    private val description: String,
    private val isOn: () -> Boolean,
    setOn: (Boolean) -> Unit,
) : ActionLink(name, { setOn(!isOn()) }) {

    private var isBold = false

    init {
        update()
    }

    fun update() {
        val on = isOn()
        isBold = on
        text = if (on) "• $name" else name
        toolTipText = "$description: ${if (on) "on" else "off"}"
    }

    /** Derived on demand instead of set once, so theme and font size changes keep applying. */
    override fun getFont(): Font? = super.getFont()?.deriveFont(if (isBold) Font.BOLD else Font.PLAIN)
}
