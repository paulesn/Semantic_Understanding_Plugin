package com.semanticunderstanding.lang.kotlin

import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.testing.ChangedSamples
import com.semanticunderstanding.testing.FoldArrows
import com.semanticunderstanding.testing.InsertedDescriptions
import com.semanticunderstanding.testing.MovedBlocks
import com.semanticunderstanding.testing.ParityFixtures
import org.jetbrains.kotlin.idea.KotlinFileType
import java.nio.file.Files

/** Verifies the Kotlin module against the golden files shared with the VS Code extension. */
class KotlinParityTest : BasePlatformTestCase() {

    fun testMatchesGoldenFiles() {
        for (source in ParityFixtures.sources("kotlin")) {
            val file = parse(source.fileName.toString(), Files.readString(source))
            val syntaxError = PsiTreeUtil.findChildOfType(file, PsiErrorElement::class.java)
            assertNull("${source.fileName}: ${syntaxError?.errorDescription}", syntaxError)
            ParityFixtures.assertMatches(source, KotlinSemanticLanguageSupport(), file, file.viewProvider.document!!)
        }
    }

    fun testCopiesAreAnalyzedInTheBackground() =
        ParityFixtures.assertCopiesMatch("kotlin", KotlinSemanticLanguageSupport(), ::parse)

    fun testInsertedDescriptionsAreFoundAgain() =
        InsertedDescriptions(KotlinSemanticLanguageSupport(), ::parse).assertFoundAgain("kotlin")

    fun testDescriptionsStayOutOfStrings() {
        val text = """
            fun html(items: List<String>) = QQQ
                <ul>
                ${'$'}{items.joinToString("") {
                    "<li>" + it + "</li>"
                }}
                </ul>
            QQQ
        """.trimIndent().replace("QQQ", "\"\"\"")
        assertEquals(
            mapOf("fun html(...)" to 0, "items.joinToString(\"\") { ... }" to null),
            InsertedDescriptions(KotlinSemanticLanguageSupport(), ::parse).placesIn("a.kt", text),
        )
    }

    fun testDescriptionsDoNotEndUpAtOtherBlocks() {
        val text = "val a = b {\n    c()\n} ?: when (d) {\n    1 -> 2\n    else -> 3\n}"
        assertNull(InsertedDescriptions(KotlinSemanticLanguageSupport(), ::parse).placesIn("a.kt", text).getValue("when (d)"))
    }

    fun testChangesMatchGoldenFile() =
        ChangedSamples(KotlinSemanticLanguageSupport(), ::parse).assertMatchesGoldenFile("kotlin")

    fun testMovedBlocksLeaveTheCodeIntact() =
        MovedBlocks(KotlinSemanticLanguageSupport(), ::parse).assertCodeStaysIntact("kotlin")

    fun testMovesMatchGoldenFile() =
        MovedBlocks(KotlinSemanticLanguageSupport(), ::parse).assertMatchesGoldenFile("kotlin")

    fun testBlocksAreOnlyDroppedWhereTheyBelong() {
        val text = """
            enum class Op {
                PLUS {
                    val a = 1
                };

                val b: Int
                    get() {
                        return 1
                    }
            }

            fun c() {
                d()
            }
            """.trimIndent()
        val blocks = MovedBlocks(KotlinSemanticLanguageSupport(), ::parse)
        // Both would look like calls with a trailing lambda
        assertEquals("UNSUITABLE", blocks.drop("a.kt", text, "PLUS { ... }", 13))
        assertEquals("UNSUITABLE", blocks.drop("a.kt", text, "b get()", 13))
        assertEquals("NO_GAP", blocks.drop("a.kt", text, "fun c(...)", 7))
    }

    /** Opening `.kts` files in an editor would start the IDE's script configuration service in the background. */
    private fun parse(fileName: String, text: String): PsiFile =
        PsiManager.getInstance(project).findFile(LightVirtualFile(fileName, KotlinFileType.INSTANCE, text))!!

    fun testEachBlockCanBeCollapsedByItsArrow() =
        FoldArrows(myFixture, KotlinSemanticLanguageSupport(), testRootDisposable).assertCollapseEachBlock("kotlin")
}
