package com.semanticunderstanding.core.ui

import com.intellij.codeInsight.hint.HintUtil
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.ui.JBUI
import java.awt.Point
import javax.swing.event.HyperlinkEvent
import javax.swing.event.HyperlinkListener

/** Tells what came of an action in the editor it was performed in. */
object EditorMessage {

    /** Performs an action when its [text] is clicked. */
    class Link(val text: String, private val perform: () -> Unit) {

        /** Swing dispatches events without the lock that reading the code requires. */
        fun onClicked() = WriteIntentReadAction.run { perform() }
    }

    private const val DURATION_MS = 10_000L
    private const val TOP_MARGIN = 8

    /**
     * Shows [message] at the top of [editor] for some seconds, or until the next click or key.
     *
     * The information hints of the platform are no alternative for actions that fold code: they appear next to the caret, which
     * may be hidden by then, and vanish as soon as the editor is scrolled.
     *
     * @param link What the user can do about it.
     */
    fun show(editor: Editor, message: String, link: Link? = null) {
        val component = editor.component
        if (!component.isShowing) return
        // Names of branches and functions may contain anything
        val linkText = link?.let { " <a href=''>${StringUtil.escapeXmlEntities(it.text)}</a>" }.orEmpty()
        val listener = HyperlinkListener { event -> if (event.eventType == HyperlinkEvent.EventType.ACTIVATED) link?.onClicked() }
        JBPopupFactory.getInstance()
            .createHtmlTextBalloonBuilder(StringUtil.escapeXmlEntities(message) + linkText, null, HintUtil.getInformationColor(), listener)
            .setHideOnLinkClick(true)
            .setFadeoutTime(DURATION_MS)
            .setShowCallout(false)
            .createBalloon()
            .show(RelativePoint(component, Point(component.width / 2, JBUI.scale(TOP_MARGIN))), Balloon.Position.below)
    }
}
