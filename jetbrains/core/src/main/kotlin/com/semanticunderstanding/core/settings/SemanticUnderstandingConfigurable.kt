package com.semanticunderstanding.core.settings

import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.JBIntSpinner
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.panel
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.exits.ExitPointController
import com.semanticunderstanding.core.fade.FadeUnrelatedController
import com.semanticunderstanding.core.split.SplitCommentController
import javax.swing.JComponent

/**
 * Settings UI registered under `Settings | Tools | Semantic Understanding`.
 *
 * Covers the LLM connection (with a guided [ProviderSetupWizard]), the look of semantic cards, the Split-View
 * Comment Pane, exit-point markers, and the "Fade Unrelated Code" mode.
 */
class SemanticUnderstandingConfigurable : SearchableConfigurable, Configurable.NoMargin {

    /** Components exist only while the page is open. */
    internal var form: Form? = null
        private set

    override fun getId(): String = CONFIGURABLE_ID

    override fun getDisplayName(): String = "Semantic Understanding"

    override fun createComponent(): JComponent {
        disposeUIResources()
        return Form().also {
            form = it
            it.reset()
        }.component
    }

    override fun isModified(): Boolean = form?.isModified() ?: false

    override fun apply() {
        form?.apply()

        EditorFactory.getInstance().allEditors.forEach { editor ->
            SplitCommentController.refreshIfActive(editor)
            SemanticFoldingController.refreshCollapsedCards(editor)
            if (!editor.isDisposed) {
                editor.contentComponent.repaint()
            }
        }
        ExitPointController.refreshAllEditors()
        FadeUnrelatedController.refreshAllEditors()
    }

    override fun reset() {
        form?.reset()
    }

    override fun disposeUIResources() {
        form?.connection?.dispose()
        form = null
    }

    /** The page's components and their binding to [SemanticUnderstandingSettings]. */
    internal class Form {

        val connection = ModelConnectionForm()
        val contextBeforeSpinner = JBIntSpinner(25, 0, MAX_CONTEXT_LINES, 5)
        val contextAfterSpinner = JBIntSpinner(10, 0, MAX_CONTEXT_LINES, 5)

        val annotationDisplayCombo = ComboBox(AnnotationDisplayMode.entries.toTypedArray())
        val maxCardLinesSpinner = JBIntSpinner(1, 1, 10)
        val includeRegionsCheckbox = JBCheckBox("Recognize region / endregion comments as virtual semantic blocks")
        val cardAccents = CardAccentForm()

        val splitShowIconCheckbox = JBCheckBox("Show a 💬 indicator in the editor where a comment is folded")
        val splitIncludeStandaloneCheckbox = JBCheckBox("Include standalone comment lines in Split-View Comment Pane")

        val showExitPointsCheckbox = JBCheckBox("Mark early exits in the gutter (return, throw, break, ?, ...)")
        val showSuspensionPointsCheckbox = JBCheckBox("Also mark suspension points (await, yield)")

        val fadeOnHoverCheckbox = JBCheckBox("Follow the mouse pointer in addition to the caret")
        val fadeOpacitySpinner = JBIntSpinner(
            35,
            SemanticUnderstandingSettings.MIN_FADE_OPACITY,
            SemanticUnderstandingSettings.MAX_FADE_OPACITY,
            5,
        )

        val component: JComponent = WidthTrackingPage(createPanel())

        init {
            showExitPointsCheckbox.addChangeListener { updateSuspensionPointsEnabled() }
        }

        private fun createPanel(): JComponent = panel {
            group("Model Connection") {
                connection.addTo(this)
                row("Context lines before block:") {
                    cell(contextBeforeSpinner)
                    label("after block:")
                    cell(contextAfterSpinner)
                }.rowComment(
                    "Surrounding source lines sent to the model together with the block to describe.",
                    MAX_LINE_LENGTH_WORD_WRAP,
                )
            }
            group("Semantic Cards") {
                row("Card annotations:") { cell(annotationDisplayCombo) }
                row("Max card comment lines:") {
                    cell(maxCardLinesSpinner).comment(
                        "Header cards (functions, classes, structs) add +1 line for the declaration header.",
                        MAX_LINE_LENGTH_WORD_WRAP,
                    )
                }
                row { cell(includeRegionsCheckbox) }
            }
            group("Card Colors") { cardAccents.addTo(this) }
            group("Split-View Comments") {
                row { cell(splitShowIconCheckbox) }
                row { cell(splitIncludeStandaloneCheckbox) }
            }
            group("Exit Points") {
                row { cell(showExitPointsCheckbox) }
                indent { row { cell(showSuspensionPointsCheckbox) } }
            }
            group("Fade Unrelated Code") {
                row { cell(fadeOnHoverCheckbox) }
                row("Contrast of faded code (%):") {
                    cell(fadeOpacitySpinner).comment("Lower values make unrelated code dimmer.")
                }
            }
        }

        fun isModified(): Boolean {
            val settings = SemanticUnderstandingSettings.getInstance()
            return connection.isModified() ||
                contextBeforeSpinner.number != settings.contextLinesBefore ||
                contextAfterSpinner.number != settings.contextLinesAfter ||
                annotationDisplayCombo.item != settings.annotationDisplayMode ||
                maxCardLinesSpinner.number != settings.maxCardSummaryLines ||
                includeRegionsCheckbox.isSelected != settings.includeRegions ||
                cardAccents.isModified() ||
                splitShowIconCheckbox.isSelected != settings.splitViewShowCommentIcon ||
                splitIncludeStandaloneCheckbox.isSelected != settings.splitViewIncludeStandaloneComments ||
                showExitPointsCheckbox.isSelected != settings.showExitPoints ||
                showSuspensionPointsCheckbox.isSelected != settings.showSuspensionPoints ||
                fadeOnHoverCheckbox.isSelected != settings.fadeOnHover ||
                fadeOpacitySpinner.number != settings.fadeOpacityPercent
        }

        fun apply() {
            val settings = SemanticUnderstandingSettings.getInstance()
            connection.apply()
            settings.contextLinesBefore = contextBeforeSpinner.number
            settings.contextLinesAfter = contextAfterSpinner.number
            settings.annotationDisplayMode = annotationDisplayCombo.item
            settings.maxCardSummaryLines = maxCardLinesSpinner.number
            settings.includeRegions = includeRegionsCheckbox.isSelected
            cardAccents.apply()
            settings.splitViewShowCommentIcon = splitShowIconCheckbox.isSelected
            settings.splitViewIncludeStandaloneComments = splitIncludeStandaloneCheckbox.isSelected
            settings.showExitPoints = showExitPointsCheckbox.isSelected
            settings.showSuspensionPoints = showSuspensionPointsCheckbox.isSelected
            settings.fadeOnHover = fadeOnHoverCheckbox.isSelected
            settings.fadeOpacityPercent = fadeOpacitySpinner.number
        }

        fun reset() {
            val settings = SemanticUnderstandingSettings.getInstance()
            connection.reset()
            contextBeforeSpinner.number = settings.contextLinesBefore
            contextAfterSpinner.number = settings.contextLinesAfter
            annotationDisplayCombo.item = settings.annotationDisplayMode
            maxCardLinesSpinner.number = settings.maxCardSummaryLines
            includeRegionsCheckbox.isSelected = settings.includeRegions
            cardAccents.reset()
            splitShowIconCheckbox.isSelected = settings.splitViewShowCommentIcon
            splitIncludeStandaloneCheckbox.isSelected = settings.splitViewIncludeStandaloneComments
            showExitPointsCheckbox.isSelected = settings.showExitPoints
            showSuspensionPointsCheckbox.isSelected = settings.showSuspensionPoints
            fadeOnHoverCheckbox.isSelected = settings.fadeOnHover
            fadeOpacitySpinner.number = settings.fadeOpacityPercent
            updateSuspensionPointsEnabled()
        }

        private fun updateSuspensionPointsEnabled() {
            showSuspensionPointsCheckbox.isEnabled = showExitPointsCheckbox.isSelected
        }
    }

    companion object {
        const val CONFIGURABLE_ID = "com.semanticunderstanding.settings"
        private const val MAX_CONTEXT_LINES = 200
    }
}
