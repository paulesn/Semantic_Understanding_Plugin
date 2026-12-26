package com.semanticunderstanding.lang.python

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.testing.ChangedSamples
import com.semanticunderstanding.testing.FoldArrows
import com.semanticunderstanding.testing.InsertedDescriptions
import com.semanticunderstanding.testing.MovedBlocks
import com.semanticunderstanding.testing.ParityFixtures
import java.nio.file.Files

/** Verifies the Python module against the golden files shared with the VS Code extension. */
class PythonParityTest : BasePlatformTestCase() {

    fun testMatchesGoldenFiles() {
        for (source in ParityFixtures.sources("python")) {
            val file = myFixture.configureByText(source.fileName.toString(), Files.readString(source))
            ParityFixtures.assertMatches(source, PythonSemanticLanguageSupport(), file, myFixture.editor.document)
        }
    }

    fun testCopiesAreAnalyzedInTheBackground() =
        ParityFixtures.assertCopiesMatch("python", PythonSemanticLanguageSupport(), myFixture::configureByText)

    fun testInsertedDescriptionsAreFoundAgain() =
        InsertedDescriptions(PythonSemanticLanguageSupport(), myFixture::configureByText).assertFoundAgain("python")

    fun testDescriptionsStayOutOfStringsAndContinuedLines() {
        val text = """
            names = \
                [
                    n for n in items
                ]
            text = f'''
            {", ".join(
                [n
                for n in others]
            )}
            '''
            for name in names:
                print(name)
        """.trimIndent()
        assertEquals(
            mapOf("[… for n in items]" to null, "[… for n in others]" to null, "for name in names" to 10),
            InsertedDescriptions(PythonSemanticLanguageSupport(), myFixture::configureByText).placesIn("a.py", text),
        )
    }

    fun testDescriptionsDoNotEndUpAtOtherBlocks() {
        val text = "for item in [\n    entry\n    for entry in entries\n]:\n    show(item)\n    log(item)"
        assertEquals(
            mapOf("for item in [ entry for entry in entries ]" to 0, "[… for entry in entries]" to null),
            InsertedDescriptions(PythonSemanticLanguageSupport(), myFixture::configureByText).placesIn("a.py", text),
        )
    }

    fun testChangesMatchGoldenFile() =
        ChangedSamples(PythonSemanticLanguageSupport(), myFixture::configureByText).assertMatchesGoldenFile("python")

    fun testMovedBlocksLeaveTheCodeIntact() =
        MovedBlocks(PythonSemanticLanguageSupport(), myFixture::configureByText).assertCodeStaysIntact("python")

    fun testMovesMatchGoldenFile() =
        MovedBlocks(PythonSemanticLanguageSupport(), myFixture::configureByText).assertMatchesGoldenFile("python")

    fun testEachBlockCanBeCollapsedByItsArrow() =
        FoldArrows(myFixture, PythonSemanticLanguageSupport(), testRootDisposable).assertCollapseEachBlock("python")
}
