package com.semanticunderstanding.lang.java

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.testing.ChangedSamples
import com.semanticunderstanding.testing.FoldArrows
import com.semanticunderstanding.testing.InsertedDescriptions
import com.semanticunderstanding.testing.MovedBlocks
import com.semanticunderstanding.testing.ParityFixtures
import java.nio.file.Files

/** Verifies the Java module against the golden files shared with the VS Code extension. */
class JavaParityTest : BasePlatformTestCase() {

    fun testMatchesGoldenFiles() {
        for (source in ParityFixtures.sources("java")) {
            val file = myFixture.configureByText(source.fileName.toString(), Files.readString(source))
            ParityFixtures.assertMatches(source, JavaSemanticLanguageSupport(), file, myFixture.editor.document)
        }
    }

    fun testCopiesAreAnalyzedInTheBackground() =
        ParityFixtures.assertCopiesMatch("java", JavaSemanticLanguageSupport(), myFixture::configureByText)

    fun testInsertedDescriptionsAreFoundAgain() =
        InsertedDescriptions(JavaSemanticLanguageSupport(), myFixture::configureByText).assertFoundAgain("java")

    fun testDescriptionsStayOutOfStringsAndComments() {
        val text = """
            class A {
                String a = QQQ
                    abc
                    QQQ.lines().map(x -> {
                        return x;
                    }).toList();

                /* Not a description
                 */ void b() {
                    c();
                }
            }
        """.trimIndent().replace("QQQ", "\"\"\"")
        assertEquals(
            // The comment above the statement would describe the chain, that above the other comment still the method
            mapOf("class A" to 0, "\"\"\" abc \"\"\".lines().map().toList()" to 1, "x -> { ... }" to null, "b(...)" to 7),
            InsertedDescriptions(JavaSemanticLanguageSupport(), myFixture::configureByText).placesIn("A.java", text),
        )
    }

    fun testDescriptionsDoNotEndUpAtOtherBlocks() {
        val text = "enum Op {\n    PLUS {\n        int a;\n    }, MINUS {\n        int a;\n    }\n}"
        assertEquals(
            mapOf("enum Op" to 0, "PLUS" to 1, "MINUS" to null),
            InsertedDescriptions(JavaSemanticLanguageSupport(), myFixture::configureByText).placesIn("A.java", text),
        )
    }

    fun testChangesMatchGoldenFile() =
        ChangedSamples(JavaSemanticLanguageSupport(), myFixture::configureByText).assertMatchesGoldenFile("java")

    fun testMovedBlocksLeaveTheCodeIntact() =
        MovedBlocks(JavaSemanticLanguageSupport(), myFixture::configureByText).assertCodeStaysIntact("java")

    fun testMovesMatchGoldenFile() =
        MovedBlocks(JavaSemanticLanguageSupport(), myFixture::configureByText).assertMatchesGoldenFile("java")

    fun testBlocksAreOnlyDroppedWhereTheyBelong() {
        val text = """
            enum Op {
                PLUS {
                    int a;
                };

                void b() {
                    c();
                    if (d) {
                        e();
                    }
                }
            }
            """.trimIndent()
        val blocks = MovedBlocks(JavaSemanticLanguageSupport(), myFixture::configureByText)
        assertEquals("UNSUITABLE", blocks.drop("Op.java", text, "if (d)", 6))
        assertEquals("UNSUITABLE", blocks.drop("Op.java", text, "PLUS", 7))
        assertEquals(text.replace("        c();\n", "").replace("        }\n", "        }\n        c();\n"), blocks.drop("Op.java", text, "if (d)", 7))
    }

    fun testEachBlockCanBeCollapsedByItsArrow() =
        FoldArrows(myFixture, JavaSemanticLanguageSupport(), testRootDisposable).assertCollapseEachBlock("java")
}
