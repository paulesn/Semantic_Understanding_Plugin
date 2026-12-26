package com.semanticunderstanding.lang.tsjs

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.testing.ChangedSamples
import com.semanticunderstanding.testing.FoldArrows
import com.semanticunderstanding.testing.InsertedDescriptions
import com.semanticunderstanding.testing.MovedBlocks
import com.semanticunderstanding.testing.ParityFixtures
import java.nio.file.Files

/** Verifies the TypeScript/JavaScript module against the golden files shared with the VS Code extension. */
class TsJsParityTest : BasePlatformTestCase() {

    fun testMatchesGoldenFiles() {
        for (source in ParityFixtures.sources("tsjs")) {
            val file = myFixture.configureByText(source.fileName.toString(), Files.readString(source))
            ParityFixtures.assertMatches(source, TsJsSemanticLanguageSupport(), file, myFixture.editor.document)
        }
    }

    fun testCopiesAreAnalyzedInTheBackground() =
        ParityFixtures.assertCopiesMatch("tsjs", TsJsSemanticLanguageSupport(), myFixture::configureByText)

    fun testInsertedDescriptionsAreFoundAgain() =
        InsertedDescriptions(TsJsSemanticLanguageSupport(), myFixture::configureByText).assertFoundAgain("tsjs")

    fun testDescriptionsStayOutOfTemplateLiterals() {
        val text = """
            function render(items) {
              return `
                <ul>
                  ${'$'}{items.map(item => {
                    if (item.isNew) {
                      return `<b>${'$'}{item.name}</b>`;
                    }
                    return item.name;
                  })}
                </ul>`;
            }
        """.trimIndent()
        assertEquals(
            // The statements inside of ${'$'}{...} are ordinary code again
            mapOf("function render(...)" to 0, "item => { ... }" to null, "if (item.isNew)" to 4),
            InsertedDescriptions(TsJsSemanticLanguageSupport(), myFixture::configureByText).placesIn("a.ts", text),
        )
    }

    fun testDescriptionsDoNotEndUpAtOtherBlocks() {
        val text = """
            run((error) => {
                a();
            }, () => { if (ready) {
                b();
            }
                c();
            }, items
                .map((item) => item.name)
                .filter((name) => name)
                .sort());
        """.trimIndent()
        assertEquals(
            mapOf("(error) => { ... }" to 0, "() => { ... }" to 3, "if (ready)" to null, "items.map().filter().sort()" to null),
            InsertedDescriptions(TsJsSemanticLanguageSupport(), myFixture::configureByText).placesIn("a.ts", text),
        )
    }

    fun testChangesMatchGoldenFile() =
        ChangedSamples(TsJsSemanticLanguageSupport(), myFixture::configureByText).assertMatchesGoldenFile("tsjs")

    fun testMovedBlocksLeaveTheCodeIntact() =
        MovedBlocks(TsJsSemanticLanguageSupport(), myFixture::configureByText).assertCodeStaysIntact("tsjs")

    fun testMovesMatchGoldenFile() =
        MovedBlocks(TsJsSemanticLanguageSupport(), myFixture::configureByText).assertMatchesGoldenFile("tsjs")

    fun testBlocksAreOnlyDroppedWhereTheyBelong() {
        val text = "const a = {\n    load() {\n        b();\n    },\n    save() {\n        c();\n    }\n};\nd();"
        val blocks = MovedBlocks(TsJsSemanticLanguageSupport(), myFixture::configureByText)
        assertEquals("UNSUITABLE", blocks.drop("a.ts", text, "save(...)", 10))
        assertEquals(
            "const a = {\n    save() {\n        c();\n    },\n    load() {\n        b();\n    }\n};\nd();",
            blocks.drop("a.ts", text, "save(...)", 2),
        )
    }

    fun testEachBlockCanBeCollapsedByItsArrow() =
        FoldArrows(myFixture, TsJsSemanticLanguageSupport(), testRootDisposable).assertCollapseEachBlock("tsjs")
}
