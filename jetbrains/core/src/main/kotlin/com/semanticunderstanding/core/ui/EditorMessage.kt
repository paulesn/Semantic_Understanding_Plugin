package com.semanticunderstanding.core.ui

import com.intellij.codeInsight.hint.HintUtil
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.ui.JBUI
import java.awt.Point

/** Tells what came of an action in the editor it was performed in. */
object EditorMessage {

    private const val DURATION_MS = 10_000L
    private const val TOP_MARGIN = 8

    /**
     * Shows [message] at the top of [editor] for some seconds, or until the next click or key.
     *
     * The information hints of the platform are no alternative for actions that fold code: they appear next to the caret, which
     * may be hidden by then, and vanish as soon as the editor is scrolled.
     */
    fun show(editor: Editor, message: String) {
        val component = editor.component
        if (!component.isShowing) return
        JBPopupFactory.getInstance()
            // Names of branches and functions may contain anything
            .createHtmlTextBalloonBuilder(StringUtil.escapeXmlEntities(message), null, HintUtil.getInformationColor(), null)
            .setFadeoutTime(DURATION_MS)
            .setShowCallout(false)
            .createBalloon()
            .show(RelativePoint(component, Point(component.width / 2, JBUI.scale(TOP_MARGIN))), Balloon.Position.below)
    }
}
