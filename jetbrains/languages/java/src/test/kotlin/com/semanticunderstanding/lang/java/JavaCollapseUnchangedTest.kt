package com.semanticunderstanding.lang.java

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.editor.FoldStatePersistenceService
import com.semanticunderstanding.testing.FoldArrows

/** Shows only the code that has changed next to the folds of the Java plugin, which hide some of it on their own. */
class JavaCollapseUnchangedTest : BasePlatformTestCase() {

    private val former = """
        import java.io.File;
        import java.util.List;
        import java.util.Map;

        class A {
            int size() {
                return size;
            }

            int count() {
                return count;
            }

            void run() {
                one();
                two();
            }
        }
    """.trimIndent()

    private val hint = "Run the command again to go back."

    fun testFoldsOfTheIdeThatHideAChangeAreExpanded() {
        val arrows = open(former.replace("return size", "return size + 1"))
        assertTrue(arrows.click(0))
        assertEquals("Imports, and the two parts of each getter", setOf(0, 5, 6, 9, 10), collapsedStarts(arrows))
        assertEquals("1 block changed since yesterday. $hint", arrows.collapseUnchanged(former))
        assertEquals(listOf(9..11, 13..16), arrows.cards())
        assertEquals("Nothing has changed in the imports", setOf(0), collapsedStarts(arrows))
    }

    fun testChangedImportsAreExpanded() {
        for (text in listOf(former.replace("java.util.List", "java.util.Set"), former.replace("import java.util.List;\n", ""))) {
            val arrows = open(text)
            assertTrue(arrows.click(0))
            assertTrue(0 in collapsedStarts(arrows))
            assertEquals("Code outside of blocks changed since yesterday. $hint", arrows.collapseUnchanged(former))
            assertEquals(emptySet<Int>(), collapsedStarts(arrows))
            assertEquals("The class with its methods", 4, arrows.cards().size)
        }
    }

    fun testFoldsWithinChangedLinesAreExpanded() {
        val arrows = open(former.replace("one()", "one(\"text\")"))
        fold("\"text\"", "...")
        assertTrue("..." in arrows.collapsedFolds())
        arrows.collapseUnchanged(former)
        assertFalse("..." in arrows.collapsedFolds())
        // Like "Fold Selection", which creates a fold and collapses it at once, as the IDE does
        fold("two()", "chosen")
        assertTrue("The user decides", "chosen" in arrows.collapsedFolds())
    }

    fun testACardKeptBecauseOfASyntaxErrorDoesNotHideAChange() {
        val arrows = open(former.replace("two()", "two2()"))
        arrows.expandAll()
        assertTrue(arrows.click(13))
        assertEquals(listOf(13..16), arrows.cards())
        // From here on, the rest of the file is a comment
        val document = myFixture.editor.document
        WriteCommandAction.runWriteCommandAction(project) { document.insertString(document.text.indexOf("    int count"), "    /*\n") }
        arrows.sync()
        assertEquals("The user has not expanded it", listOf(14..17), arrows.cards())
        arrows.collapseUnchanged(former)
        assertFalse(arrows.cards().any { 15 in it })
    }

    fun testAnUnclosedCommentDoesNotLeaveACardWithAChange() {
        val arrows = open(former.replace("two()", "two2()"))
        arrows.expandAll()
        assertTrue(arrows.click(13))
        val document = myFixture.editor.document
        // Nothing is left of the class
        WriteCommandAction.runWriteCommandAction(project) { document.insertString(document.text.indexOf("class A"), "/*\n") }
        arrows.sync()
        assertEquals("The user has not expanded it", listOf(14..17), arrows.cards())
        arrows.collapseUnchanged(former)
        assertEquals(emptyList<IntRange>(), arrows.cards())
        assertTrue(arrows.restoreFormerCards())
        WriteCommandAction.runWriteCommandAction(project) { document.text.indexOf("/*\n").let { document.deleteString(it, it + 3) } }
        arrows.sync()
        assertEquals("Going back does not lose cards that cannot be shown", listOf(13..16), arrows.cards())
    }

    fun testFoldsTheIdeCreatesLaterDoNotHideAChange() {
        val changed = former.replace("java.util.List", "java.util.Set").replace("return size", "return size + 1")
        val arrows = FoldArrows(myFixture, JavaSemanticLanguageSupport(), testRootDisposable)
        arrows.open("A.java", changed, hasFolds = false)
        assertEquals(emptySet<Int>(), collapsedStarts(arrows))
        arrows.collapseUnchanged(former)
        arrows.createFolds()
        assertEquals("The unchanged getter is a card", listOf(9..11, 13..16), arrows.cards())
        assertEquals("The changed one is open", emptySet<Int>(), collapsedStarts(arrows).filterTo(mutableSetOf()) { it !in 9..11 })

        arrows.click(0)
        assertEquals("From now on, the user decides", setOf(0), collapsedStarts(arrows).filterTo(mutableSetOf()) { it !in 9..11 })
        arrows.createFolds(afterEdit = true)
        assertEquals(setOf(0), collapsedStarts(arrows).filterTo(mutableSetOf()) { it !in 9..11 })
    }

    fun testAnImportAddedNextToTheFoldedOnesStaysVisible() {
        for (place in listOf(former.indexOf("import java.io"), former.indexOf("\nclass"))) {
            val arrows = open(former)
            assertTrue(arrows.click(0))
            WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(place, "import java.util.Set;\n") }
            val before = arrows.collapsedFoldLines().filter { it.first < 4 }
            arrows.collapseUnchanged(former)
            assertEquals("Only the other imports are folded", before, arrows.collapsedFoldLines().filter { it.first < 4 })
            // The IDE replaces its fold a moment later by one with the new line, which is as collapsed as the former one was
            arrows.createFolds(afterEdit = true)
            assertEquals("import inserted at $place", emptyList<IntRange>(), arrows.collapsedFoldLines().filter { it.first < 4 })
        }
    }

    fun testSavedCardsAreNotForgottenWhileTheirCodeIsHidden() {
        val arrows = open(former.replace("two()", "two2()"))
        arrows.expandAll()
        assertTrue(arrows.click(13))
        val saved = FoldStatePersistenceService.getInstance(project).state.collapsedKeysByFile.mapValues { it.value.toMutableList() }
        assertEquals(1, saved.values.single().size)
        arrows.open("A.java", "/*\n" + former.replace("two()", "two2()"), FoldStatePersistenceService.State(saved.toMutableMap()))
        assertEquals(emptyList<IntRange>(), arrows.cards())
        arrows.collapseUnchanged(former)
        val document = myFixture.editor.document
        WriteCommandAction.runWriteCommandAction(project) { document.deleteString(0, 3) }
        arrows.sync()
        assertEquals(listOf(13..16), arrows.cards())
    }

    fun testGoingBackWaitsForCardsHiddenSinceTheLastAnalysis() {
        // Everything has changed, so that there are no cards in between
        val arrows = open(former.replace("two()", "two2()").replace("return size", "return -size").replace("return count", "return -count"))
        arrows.expandAll()
        assertTrue(arrows.click(13))
        arrows.collapseUnchanged(former)
        assertEquals(emptyList<IntRange>(), arrows.cards())
        val document = myFixture.editor.document
        WriteCommandAction.runWriteCommandAction(project) { document.insertString(document.text.indexOf("class A"), "/*\n") }
        arrows.collapseUnchanged(former)
        assertTrue(arrows.restoreFormerCards())
        WriteCommandAction.runWriteCommandAction(project) { document.text.indexOf("/*\n").let { document.deleteString(it, it + 3) } }
        arrows.sync()
        assertEquals(listOf(13..16), arrows.cards())
    }

    private fun fold(text: String, placeholder: String) {
        val foldingModel = myFixture.editor.foldingModel
        val start = myFixture.editor.document.text.indexOf(text)
        foldingModel.runBatchFoldingOperation {
            foldingModel.addFoldRegion(start, start + text.length, placeholder)!!.isExpanded = false
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun collapsedStarts(arrows: FoldArrows): Set<Int> = arrows.collapsedFoldLines().mapTo(mutableSetOf()) { it.first }

    private fun open(text: String) =
        FoldArrows(myFixture, JavaSemanticLanguageSupport(), testRootDisposable).also { it.open("A.java", text) }
}
