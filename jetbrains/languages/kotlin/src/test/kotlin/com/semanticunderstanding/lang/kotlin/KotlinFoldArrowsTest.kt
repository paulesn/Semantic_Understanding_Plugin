package com.semanticunderstanding.lang.kotlin

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.testing.FoldArrows

/** Blocks next to the folds of the Kotlin plugin. */
class KotlinFoldArrowsTest : BasePlatformTestCase() {

    fun testFoldsBetweenParametersAreLeftAlone() {
        val arrows = open(
            """
            class Settings(
                /**
                 * Shown first.
                 */
                val name: String,
                val sizes: List<Int> = listOf(
                    1,
                    2,
                ),
            ) : Base() {
                fun reset() {
                    clear()
                    load()
                }
            }
            """,
        )
        for (line in listOf(1, 5)) {
            arrows.expandAll()
            assertTrue("There is an arrow on line $line", arrows.click(line))
            assertEquals(emptyList<IntRange>(), arrows.cards())
            assertEquals(1, arrows.collapsedFolds().size)
        }
        arrows.expandAll()
        assertTrue("The arrow next to the name of the class", arrows.click(0))
        assertEquals(listOf(0..14), arrows.cards())
    }

    fun testTheLastStatementOfAClauseIsLeftAlone() {
        val arrows = open(
            """
            fun load() {
                try {
                    read()
                    check()
                } catch (e: IOException) {
                    throw UncheckedIOException(
                        "Unreadable",
                        e,
                    )
                } finally {
                    close()
                    log()
                }
            }
            """,
        )
        assertTrue(arrows.click(5))
        assertEquals(emptyList<IntRange>(), arrows.cards())
        assertEquals(1, arrows.collapsedFolds().size)
        arrows.expandAll()
        assertTrue(arrows.click(1))
        assertEquals(listOf(1..12), arrows.cards())
    }

    private fun open(text: String) =
        FoldArrows(myFixture, KotlinSemanticLanguageSupport(), testRootDisposable).also { it.open("a.kt", text.trimIndent()) }
}
