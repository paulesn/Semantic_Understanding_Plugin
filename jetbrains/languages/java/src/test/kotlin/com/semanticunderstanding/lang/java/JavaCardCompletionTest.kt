package com.semanticunderstanding.lang.java

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.extensions.ExtensionPoint
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.fixtures.CompletionAutoPopupTester
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.testing.PluginDescriptor

/** The completion popup that opens while typing, which only works in tests running outside of the UI thread. */
class JavaCardCompletionTest : BasePlatformTestCase() {

    private val source = """
        class A {
            void one(int a) {
                int value = 1;
                while (a > 1) {
                    one(2);
                }
            }
        }
    """.trimIndent()

    override fun runInDispatchThread(): Boolean = false

    override fun setUp() {
        super.setUp()
        val area = ApplicationManager.getApplication().extensionArea
        if (!area.hasExtensionPoint(SemanticLanguageRegistry.EP_NAME)) {
            area.registerExtensionPoint(
                SemanticLanguageRegistry.EP_NAME.name,
                SemanticLanguageSupport::class.java.name,
                ExtensionPoint.Kind.INTERFACE,
                true,
            )
        }
        SemanticLanguageRegistry.EP_NAME.point.registerExtension(JavaSemanticLanguageSupport(), testRootDisposable)
        PluginDescriptor.registerEditorHandlers(testRootDisposable)
    }

    fun testNoPopupForACharacterThatOnlyExpandsACard() {
        myFixture.configureByText("A.java", source)
        val editor = myFixture.editor
        runInEdtAndWait {
            val controller = SemanticFoldingController(editor)
            Disposer.register(testRootDisposable, controller)
            editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, controller)
            controller.collapseRange(3, 5)
            editor.caretModel.moveToOffset(source.indexOf("        while"))
            assertEquals(1, cardCount())
        }
        val tester = CompletionAutoPopupTester(myFixture)
        tester.runWithAutoPopupEnabled {
            tester.typeWithPauses("v")
            assertEquals(source, editor.document.text)
            assertEquals(0, runInEdtAndGet { cardCount() })
            assertNull(tester.lookup)

            tester.typeWithPauses("v")
            assertTrue(editor.document.text, "\nv        while" in editor.document.text)
            assertNotNull(tester.lookup)
        }
    }

    private fun cardCount(): Int = myFixture.editor.foldingModel.allFoldRegions.count { it is CustomFoldRegion && it.isValid }
}
