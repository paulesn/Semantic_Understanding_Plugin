package com.semanticunderstanding.core.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

class BlockExtractionTest : FakeLanguageTestCase() {

    private fun blocksOf(text: String): List<String> {
        val file = myFixture.configureByText("sample.fakepy", "def current():\n    pass")
        val language = checkNotNull(SemanticLanguageRegistry.forEditor(myFixture.editor))
        val task = Callable {
            ReadAction.nonBlocking<List<String>> {
                val extracted = checkNotNull(BlockExtraction.Copy.of(file, language, text)).extract()
                extracted.blocks.map { block ->
                    val lines = "${block.startLine}-${block.endLine} ${block.summary}"
                    if (extracted.isCommentDelimited(block)) "$lines (comments)" else lines
                }
            }.executeSynchronously()
        }
        return ApplicationManager.getApplication().executeOnPooledThread(task).get(1, TimeUnit.MINUTES)
    }

    fun testCopiesHaveAllKindsOfBlocks() {
        val text = "def load():\n    # @step: Read\n    for a in b:\n        c()\n    # @end\n\n# region Rest\nd()\n# endregion"
        val expected = listOf("0-4 def load()", "1-4 Read (comments)", "2-3 for a in b", "6-8 Rest (comments)")
        assertEquals(expected, blocksOf(text))
        assertEquals("Windows line breaks", expected, blocksOf(text.replace("\n", "\r\n")))
        assertEquals("old Mac line breaks", expected, blocksOf(text.replace("\n", "\r")))
    }

    fun testEmptyCopiesHaveNoBlocks() {
        assertEquals(emptyList<String>(), blocksOf(""))
        assertEquals(emptyList<String>(), blocksOf("\n"))
    }

    fun testCopiesDoNotAffectTheFile() {
        blocksOf("def other():\n    pass")
        assertEquals("def current():\n    pass", myFixture.file.text)
        assertEquals("def current():\n    pass", myFixture.editor.document.text)
    }
}
