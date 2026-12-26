package com.semanticunderstanding.lang.rust

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.testing.FoldArrows

/** Blocks next to the folds of the Rust plugin. */
class RustFoldArrowsTest : BasePlatformTestCase() {

    fun testAnArrowCollapsesAllBranches() {
        val arrows = open(
            """
            fn resolve(base_dir: &Path) -> PathBuf {
                let effective_base_dir = if base_dir.is_file() {
                    base_dir.parent().unwrap_or_else(|| Path::new("."))
                } else {
                    base_dir
                };
                effective_base_dir.join("x")
            }
            """,
        )
        assertTrue(arrows.click(1))
        assertEquals(listOf(1..5), arrows.cards())
        assertEquals(emptyList<String>(), arrows.collapsedFolds())
    }

    fun testAnArrowBelowADescriptionCollapsesAllBranches() {
        val arrows = open(
            """
            fn check(size: usize) {
                // Oversized frames never reach the parser
                if size > LIMIT
                    && !is_trusted()
                {
                    reject();
                } else {
                    parse();
                }
                done();
            }
            """,
        )
        assertTrue(arrows.click(4))
        assertEquals(listOf(1..8), arrows.cards())
    }

    fun testADescriptionHasAnArrowIfThatOfTheCodeIsHidden() {
        val arrows = open(
            """
            fn run(orders: &[Order]) {
                // Describes the loop, not the closure in its head
                for bucket in orders.chunk_by(|a, b| {
                    a.day == b.day
                }) {
                    flush(bucket);
                }
            }
            """,
        )
        assertFalse("The line has the arrow of the closure", arrows.click(4))
        assertTrue(arrows.click(1))
        assertEquals(listOf(1..6), arrows.cards())
    }

    fun testAnArrowCollapsesAOneLineFunction() {
        val arrows = open(
            """
            fn first(value: i32) -> i32 {
                value
            }

            #[inline]
            fn second(value: i32) -> i32 {
                value
            }
            """,
        )
        assertEquals("Nothing becomes a card on its own", emptyList<IntRange>(), arrows.cards())
        arrows.expandAll()
        assertTrue(arrows.click(0))
        assertTrue(arrows.click(5))
        assertEquals(listOf(0..2, 4..7), arrows.cards())
        assertEquals(emptyList<String>(), arrows.collapsedFolds())

        arrows.expandAll()
        assertEquals(emptyList<IntRange>(), arrows.cards())
        assertEquals("All of the code is visible", emptyList<String>(), arrows.collapsedFolds())
    }

    private fun open(text: String) =
        FoldArrows(myFixture, RustSemanticLanguageSupport(), testRootDisposable).also { it.open("a.rs", text.trimIndent()) }
}
