package com.semanticunderstanding.lang.java

import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.testing.FoldArrows

/** Blocks next to the folds of the Java plugin. */
class JavaFoldArrowsTest : BasePlatformTestCase() {

    private val getter = """
        class A {
            int size() {
                return size;
            }
        }
    """

    fun testMethodsCollapsedByTheIdeAreNoCards() {
        val arrows = open(getter)
        val folds = arrows.collapsedFolds()
        assertFalse("The IDE shows the method on one line", folds.isEmpty())
        assertEquals(emptyList<IntRange>(), arrows.cards())

        assertTrue("The first click shows the code", arrows.click(1))
        assertEquals(emptyList<String>(), arrows.collapsedFolds())
        assertTrue("The second one collapses the method", arrows.click(1))
        assertEquals(listOf(1..3), arrows.cards())
    }

    fun testAnArrowCollapsesTheWholeTryStatement() {
        val arrows = open(
            """
            class A {
                void run() {
                    prepare();
                    try {
                        one();
                        two();
                    } catch (Exception e) {
                        three();
                    } finally {
                        four();
                    }
                }
            }
            """,
        )
        assertTrue(arrows.click(3))
        assertEquals(listOf(3..10), arrows.cards())
    }

    fun testStepsBelowEachOtherHaveArrows() {
        val arrows = open(
            """
            class A {
                void run() {
                    // @step: First
                    // With a description
                    one();
                    two();
                    // @end

                    // @step: Second
                    // With a description
                    three();
                    four();
                    // @end
                }
            }
            """,
        )
        assertTrue(arrows.click(2))
        assertTrue(arrows.click(8))
        assertEquals(listOf(2..6, 8..12), arrows.cards())
    }

    fun testAnArrowNextToAnAnnotationLeavesTheMethodAlone() {
        val arrows = open(
            """
            class A {
                /**
                 * Lists all orders.
                 */
                @GetMapping(
                    path = "/orders",
                    produces = "application/json"
                )
                void list() {
                    one();
                    two();
                }
            }
            """,
        )
        arrows.click(1)
        arrows.click(4)
        assertEquals(emptyList<IntRange>(), arrows.cards())
        arrows.expandAll()
        assertTrue(arrows.click(8))
        assertEquals(listOf(1..11), arrows.cards())
    }

    fun testFoldsInsideOfACallAreLeftAlone() {
        val arrows = open(
            """
            class A {
                void run(Executor executor) {
                    executor.execute(() -> {
                        // Shared by all
                        // of the requests
                        send(names);
                    });
                    Thread worker = new Thread(new Runnable() {
                        public void run() {
                            work();
                        }
                    });
                    worker.start();
                }
            }
            """,
        )
        arrows.expandAll()
        assertTrue(arrows.click(3))
        assertEquals(emptyList<IntRange>(), arrows.cards())
        assertEquals("The comment is folded", 1, arrows.collapsedFolds().size)
        arrows.expandAll()
        assertTrue(arrows.click(8))
        assertEquals("Only the method", listOf(8..10), arrows.cards())
    }

    fun testAFoldWithinALineIsLeftAlone() {
        val arrows = open(
            """
            class A {
                void run() {
                    if (ask("really.delete")) {
                        one();
                        two();
                    } else {
                        three();
                    }
                }
            }
            """,
        )
        val editor = myFixture.editor
        val start = editor.document.text.indexOf("\"really")
        editor.foldingModel.runBatchFoldingOperation {
            // Like the translations shown by the Java plugin
            editor.foldingModel.addFoldRegion(start, editor.document.text.indexOf(")) {"), "Really?")!!
        }
        editor.foldingModel.runBatchFoldingOperation {
            editor.foldingModel.allFoldRegions.single { it.placeholderText == "Really?" }.isExpanded = false
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals(emptyList<IntRange>(), arrows.cards())
        assertEquals(listOf("Really?"), arrows.collapsedFolds())
    }

    private fun open(text: String) =
        FoldArrows(myFixture, JavaSemanticLanguageSupport(), testRootDisposable).also { it.open("A.java", text.trimIndent()) }
}
