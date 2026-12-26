package com.semanticunderstanding.lang.rust

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.testing.ChangedSamples
import com.semanticunderstanding.testing.FoldArrows
import com.semanticunderstanding.testing.InsertedDescriptions
import com.semanticunderstanding.testing.MovedBlocks
import com.semanticunderstanding.testing.ParityFixtures
import java.nio.file.Files

/** Verifies the Rust module against the golden files shared with the VS Code extension. */
class RustParityTest : BasePlatformTestCase() {

    fun testMatchesGoldenFiles() {
        for (source in ParityFixtures.sources("rust")) {
            val file = myFixture.configureByText(source.fileName.toString(), Files.readString(source))
            ParityFixtures.assertMatches(source, RustSemanticLanguageSupport(), file, myFixture.editor.document)
        }
    }

    fun testCopiesAreAnalyzedInTheBackground() =
        ParityFixtures.assertCopiesMatch("rust", RustSemanticLanguageSupport(), myFixture::configureByText)

    fun testInsertedDescriptionsAreFoundAgain() =
        InsertedDescriptions(RustSemanticLanguageSupport(), myFixture::configureByText).assertFoundAgain("rust")

    fun testDescriptionsStayOutOfStrings() {
        val text = """
            fn a() {
                log("abc \
                    def", || {
                    b();
                });
            }
        """.trimIndent()
        assertEquals(
            mapOf("fn a(...)" to 0, "|| { ... }" to null),
            InsertedDescriptions(RustSemanticLanguageSupport(), myFixture::configureByText).placesIn("a.rs", text),
        )
    }

    fun testChangesMatchGoldenFile() =
        ChangedSamples(RustSemanticLanguageSupport(), myFixture::configureByText).assertMatchesGoldenFile("rust")

    fun testMovedBlocksLeaveTheCodeIntact() =
        MovedBlocks(RustSemanticLanguageSupport(), myFixture::configureByText).assertCodeStaysIntact("rust")

    fun testMovesMatchGoldenFile() =
        MovedBlocks(RustSemanticLanguageSupport(), myFixture::configureByText).assertMatchesGoldenFile("rust")

    fun testEachBlockCanBeCollapsedByItsArrow() =
        FoldArrows(myFixture, RustSemanticLanguageSupport(), testRootDisposable).assertCollapseEachBlock("rust")
}
