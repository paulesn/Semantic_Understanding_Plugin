package com.semanticunderstanding.core.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSeparator
import javax.swing.JViewport
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.SwingUtilities

/**
 * Runs [work] on a pooled thread and passes its result to [onDone] on the EDT, unless [indicator] is cancelled before,
 * which also ends requests of [work] to a server.
 *
 * [component] has to be part of the dialog waiting for the result: its modality lets [onDone] run while that
 * dialog is open. Must be called on the EDT.
 */
internal fun <T> runInBackground(component: Component, indicator: ProgressIndicator, work: () -> T, onDone: (T) -> Unit) {
    val application = ApplicationManager.getApplication()
    val modality = ModalityState.stateForComponent(component)
    application.executeOnPooledThread {
        ProgressManager.getInstance().executeProcessUnderProgress({
            val result = work()
            application.invokeLater({ if (!indicator.isCanceled) onDone(result) }, modality)
        }, indicator)
    }
}

/** Describes the number of [models], e.g. `3 models`. */
internal fun modelCount(models: List<String>): String = if (models.size == 1) "1 model" else "${models.size} models"

/**
 * Settings page around [content] following the width of the dialog: text fields shrink and hints wrap. The dialog only
 * scrolls horizontally when there is less room than the minimum width.
 *
 * Without it, the page would never get narrower than the width [content] prefers.
 *
 * The settings dialog only passes the page to its scroll pane as is if the configurable is a `Configurable.NoMargin`;
 * the margins are therefore part of the page.
 */
internal class WidthTrackingPage(private val content: JComponent) : JPanel(BorderLayout()), Scrollable {

    init {
        border = JBUI.Borders.empty(11, 16, 16, 16)
        add(content, BorderLayout.CENTER)
        // By default the current size of a separator is also its minimum, which would keep the page from shrinking
        UIUtil.uiTraverser(content).filter(JSeparator::class.java).forEach { it.minimumSize = it.preferredSize }
    }

    override fun doLayout() {
        super.doLayout()
        // Hints only know their height once they have been wrapped to the new width
        content.doLayout()
        if (parent is JViewport && preferredSize.height > height) SwingUtilities.invokeLater(::revalidate)
    }

    override fun getScrollableTracksViewportWidth(): Boolean =
        parent.let { it !is JViewport || it.width >= minimumSize.width }

    override fun getScrollableTracksViewportHeight(): Boolean = false

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
        getFontMetrics(font).height

    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
        if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width
}

/**
 * Label reporting the progress or outcome of an operation. Long messages wrap instead of widening the dialog.
 */
internal class StatusLabel : JBLabel() {

    /** The displayed message without markup. */
    var message: String = ""
        private set

    /** Shows a neutral [message], e.g. while an operation is running. */
    fun showInfo(message: String) = show(message, UIUtil.getContextHelpForeground())

    /** Shows that an operation succeeded. */
    fun showSuccess(message: String) = show(message, UIUtil.getLabelSuccessForeground())

    /** Shows why an operation failed. */
    fun showError(message: String) = show(message, NamedColorUtil.getErrorForeground())

    /** Removes the current message. */
    fun clear() = show("", UIUtil.getContextHelpForeground())

    private fun show(message: String, color: Color) {
        this.message = message
        foreground = color
        text = when {
            message.isEmpty() -> ""
            message.length <= MAX_SINGLE_LINE_LENGTH -> HtmlChunk.text(message).wrapWith("html").toString()
            else -> withBrokenWords(message)
                .wrapWith(HtmlChunk.div("width: ${WRAPPED_WIDTH}px")).wrapWith("html").toString()
        }
    }

    /** Breaks words too long for a line, such as URLs, which Swing would not wrap. */
    private fun withBrokenWords(message: String): HtmlBuilder {
        val lines = message.replace(overlongWordRegex, "$0\n").lines().map(HtmlChunk::text)
        return HtmlBuilder().appendWithSeparators(HtmlChunk.br(), lines)
    }

    private companion object {
        const val MAX_SINGLE_LINE_LENGTH = 60

        /** In CSS pixels, which Swing renders about 1.3 times as wide. */
        const val WRAPPED_WIDTH = 250
        val overlongWordRegex = Regex("""\S{40}(?=\S)""")
    }
}
