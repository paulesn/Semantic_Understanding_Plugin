package com.semanticunderstanding.core.fade

import com.intellij.openapi.application.ReadAction
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.concurrency.AppExecutorUtil

/**
 * Tests [SymbolOccurrenceResolver] against JavaScript, the reference-providing language bundled with every IDE the
 * core module is tested on.
 */
class SymbolOccurrenceResolverTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        myFixture.configureByText(
            "sample.js",
            """
            function total(items) {
                let sum = 0;
                const double = (sum) => sum * 2;
                sum += items.length;
                return `${'$'}{sum} items`;
            }
            total(unknown);
            // sum
            """.trimIndent(),
        )
    }

    fun `test finds declaration and usages but not shadowing namesakes`() {
        assertEquals(listOf(1, 3, 4), occurrenceLines("sum = 0"))
        assertEquals(listOf(1, 3, 4), occurrenceLines("sum += "))
        assertEquals(listOf(2, 2), occurrenceLines("sum * 2"))
    }

    fun `test finds usages of functions and parameters`() {
        assertEquals(listOf(0, 6), occurrenceLines("total(items"))
        assertEquals(listOf(0, 3), occurrenceLines("items.length"))
    }

    fun `test counts unresolved namesakes but none with another target`() {
        myFixture.configureByText(
            "cart.js",
            """
            function refresh() {}
            refresh();
            load().refresh();
            const other = { refresh() {} };
            other.refresh();
            // refresh later
            log("please refresh");
            """.trimIndent(),
        )
        assertEquals(listOf(0, 1, 2), occurrenceLines("refresh() {}"))
    }

    fun `test leaves unresolved symbols to the caller`() {
        assertNull(occurrenceLines("unknown"))
    }

    fun `test does not answer while indexing`() {
        DumbModeTestUtils.runInDumbModeSynchronously(project) {
            assertNull(occurrenceLines("sum = 0"))
        }
    }

    private fun occurrenceLines(anchor: String): List<Int>? {
        val document = myFixture.editor.document
        val identifier = FadeRangeCalculator.wordAt(document.text, document.text.indexOf(anchor))!!
        val promise = ReadAction.nonBlocking<List<Int>?> {
            SymbolOccurrenceResolver.findOccurrences(myFixture.editor, myFixture.file, identifier)
                ?.map { document.getLineNumber(it.startOffset) }
                ?.sorted()
        }.submit(AppExecutorUtil.getAppExecutorService())
        return PlatformTestUtil.waitForPromise(promise)
    }
}
