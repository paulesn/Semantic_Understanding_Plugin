package com.semanticunderstanding.lang.cpp

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.testing.ChangedSamples
import com.semanticunderstanding.testing.FoldArrows
import com.semanticunderstanding.testing.InsertedDescriptions
import com.semanticunderstanding.testing.MovedBlocks
import com.semanticunderstanding.testing.ParityFixtures
import java.nio.file.Files

/** Verifies the C++ module against the golden files shared with the VS Code extension. */
class CppParityTest : BasePlatformTestCase() {

    fun testMatchesGoldenFiles() {
        val sources = ParityFixtures.sources("cpp")
        // Source files take descriptions from the headers next to them.
        val files = sources.map { myFixture.addFileToProject(it.fileName.toString(), Files.readString(it)) }
        for ((source, file) in sources.zip(files)) {
            myFixture.configureFromExistingVirtualFile(file.virtualFile)
            ParityFixtures.assertMatches(source, CppSemanticLanguageSupport(), myFixture.file, myFixture.editor.document)
        }
    }

    fun testCopiesAreAnalyzedInTheBackground() =
        ParityFixtures.assertCopiesMatch("cpp", CppSemanticLanguageSupport(), myFixture::configureByText)

    fun testInsertedDescriptionsAreFoundAgain() =
        InsertedDescriptions(CppSemanticLanguageSupport(), myFixture::configureByText).assertFoundAgain("cpp")

    fun testDescriptionsStayOutOfStringsAndContinuedLines() {
        val text = """
            int a = 1 + \
                call([] {
                    return 1;
                });
            const char* text = R"(
                abc
            )"; void b() {
                c();
            }
        """.trimIndent()
        assertEquals(
            mapOf("[] { ... }" to null, "b(...)" to null),
            InsertedDescriptions(CppSemanticLanguageSupport(), myFixture::configureByText).placesIn("a.cpp", text),
        )
    }

    fun testChangesMatchGoldenFile() =
        ChangedSamples(CppSemanticLanguageSupport(), myFixture::configureByText).assertMatchesGoldenFile("cpp")

    fun testMovedBlocksLeaveTheCodeIntact() =
        MovedBlocks(CppSemanticLanguageSupport(), myFixture::configureByText).assertCodeStaysIntact("cpp")

    fun testMovesMatchGoldenFile() =
        MovedBlocks(CppSemanticLanguageSupport(), myFixture::configureByText).assertMatchesGoldenFile("cpp")

    /** The IDE of this test only matches braces, among them those in raw strings and in branches of the preprocessor. */
    fun testEachBlockCanBeCollapsedByItsArrow() =
        FoldArrows(myFixture, CppSemanticLanguageSupport(), testRootDisposable)
            .assertCollapseEachBlock("cpp", unreachable = setOf("preprocessor.cpp:38", "preprocessor.cpp:73", "steps.cpp:20"))
}
