package com.semanticunderstanding.core.ui

import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.UIUtil
import com.semanticunderstanding.core.exits.ExitPointController
import com.semanticunderstanding.core.exits.ToggleExitPointsAction
import com.semanticunderstanding.core.fade.FadeUnrelatedController
import com.semanticunderstanding.core.fade.ToggleFadeUnrelatedAction
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings

/**
 * Tests that the mode toggles in the status bar stay in sync with Settings and the toggle actions.
 */
class SemanticFoldStatusBarWidgetTest : BasePlatformTestCase() {

    private lateinit var widget: CustomStatusBarWidget

    override fun setUp() {
        super.setUp()
        SemanticUnderstandingSettings.getInstance().loadState(SemanticUnderstandingSettings.State())
        widget = SemanticFoldStatusBarWidgetFactory().createWidget(project) as CustomStatusBarWidget
        Disposer.register(testRootDisposable, widget)
    }

    override fun tearDown() {
        try {
            SemanticUnderstandingSettings.getInstance().loadState(SemanticUnderstandingSettings.State())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun `test clicking a toggle switches the mode and marks it`() {
        assertEquals(listOf("Collapse All", "Expand All", "Split Comments", "• Exit Points", "Fade"), linkTexts())
        assertTrue(link("• Exit Points").font.isBold)
        assertFalse(link("Fade").font.isBold)

        link("Fade").doClick()
        assertTrue(FadeUnrelatedController.isEnabled())
        assertTrue(link("• Fade").font.isBold)

        link("• Exit Points").doClick()
        assertFalse(ExitPointController.isEnabled())
        assertEquals("Exit Points", linkTexts()[3])
    }

    fun `test toggles follow actions and settings changes`() {
        myFixture.configureByText("sample.txt", "text")
        myFixture.testAction(ToggleFadeUnrelatedAction())
        myFixture.testAction(ToggleExitPointsAction())
        assertEquals(listOf("Exit Points", "• Fade"), linkTexts().takeLast(2))

        SemanticUnderstandingSettings.getInstance().showExitPoints = true
        SemanticUnderstandingSettings.getInstance().fadeUnrelatedEnabled = false
        ExitPointController.refreshAllEditors()
        FadeUnrelatedController.refreshAllEditors()
        assertEquals(listOf("• Exit Points", "Fade"), linkTexts().takeLast(2))
    }

    private fun links(): List<ActionLink> = UIUtil.findComponentsOfType(widget.component, ActionLink::class.java)

    private fun linkTexts(): List<String> = links().map { it.text }

    private fun link(text: String): ActionLink = links().single { it.text == text }
}
