// The platform offers no other way to show the folds it has stored on disk
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package com.semanticunderstanding.lang.java

import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.codeInsight.folding.impl.CodeFoldingManagerImpl
import com.intellij.codeInsight.folding.impl.CodeFoldingZombie
import com.intellij.codeInsight.folding.impl.FoldLimb
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.util.Key
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.testing.FoldArrows

/**
 * When a file is opened again, the IDE first shows the folds it remembers from the last time. It creates the final ones later and
 * collapses them as they are by default. Neither may hide a change.
 */
class JavaRememberedFoldsTest : BasePlatformTestCase() {

    private val former = """
        class A {
            int size() {
                return size;
            }

            void run() {
                one();
                two();
            }
        }
    """.trimIndent()

    private lateinit var arrows: FoldArrows
    private lateinit var rememberedFolds: CodeFoldingZombie

    override fun setUp() {
        super.setUp()
        val changed = former.replace("return size", "return size + 1")
        arrows = FoldArrows(myFixture, JavaSemanticLanguageSupport(), testRootDisposable)
        arrows.open("A.java", changed)
        val folds = myFixture.editor.foldingModel.allFoldRegions
            .filter { it !is CustomFoldRegion && CodeFoldingManager.getInstance(project).isCollapsedByDefault(it) != null }
        rememberedFolds = CodeFoldingZombie(folds.map { FoldLimb(it) })
        assertEquals("The changed getter", setOf(1, 2), collapsedStarts())

        arrows.open("A.java", changed, hasFolds = false)
        // The fixture uses the same editor again, which already had its folds
        val key = CodeFoldingManagerImpl::class.java.getDeclaredField("FOLDINGS_INITIALIZED_KEY").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        myFixture.editor.putUserData(key.get(null) as Key<Any>, null)
    }

    fun testFoldsShownBeforeTheCommand() {
        showRememberedFolds()
        assertEquals(setOf(1, 2), collapsedStarts())
        arrows.collapseUnchanged(former)
        assertEquals(emptySet<Int>(), collapsedStarts())
        arrows.createFolds()
        assertEquals(emptySet<Int>(), collapsedStarts())
    }

    fun testFoldsShownAfterTheCommand() {
        arrows.collapseUnchanged(former)
        showRememberedFolds()
        arrows.createFolds()
        assertEquals(emptySet<Int>(), collapsedStarts())
    }

    private fun showRememberedFolds() {
        rememberedFolds.applyState(myFixture.editor as EditorEx)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun collapsedStarts(): Set<Int> = arrows.collapsedFoldLines().mapTo(mutableSetOf()) { it.first }
}
