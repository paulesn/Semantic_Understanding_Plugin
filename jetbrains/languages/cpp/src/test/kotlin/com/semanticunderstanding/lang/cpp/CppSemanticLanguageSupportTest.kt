package com.semanticunderstanding.lang.cpp

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.blocks.SemanticBlock

/** Covers the connection of the scanner to documents and files; the scanner itself has plain unit tests. */
class CppSemanticLanguageSupportTest : BasePlatformTestCase() {

    private val support = CppSemanticLanguageSupport()

    private fun function(): SemanticBlock {
        support.prepare(myFixture.file, myFixture.editor.document)
        return support.extractPsiBlocks(myFixture.file, myFixture.editor.document).single()
    }

    fun testSupportsFilesByExtension() {
        for (name in listOf("a.c", "a.CPP", "a.hpp", "a.ixx", "a.cu", "a.h++")) {
            assertTrue(name, support.supports(myFixture.addFileToProject(name, "").virtualFile))
        }
        assertFalse(support.supports(myFixture.addFileToProject("a.rs", "").virtualFile))
        assertFalse(support.supports(null))
    }

    fun testReadsHeaderFromIncludeDirectoryAndNoticesChanges() {
        val header = myFixture.addFileToProject("include/net.hpp", "/// Sends data\r\n/// @return Bytes sent\r\nint send();")
        myFixture.configureFromExistingVirtualFile(
            myFixture.addFileToProject("src/net.cpp", "int send() {\n    return 1;\n}").virtualFile,
        )

        with(function()) {
            assertEquals("Sends data", summary)
            assertEquals("net.hpp", externalDescriptionSource)
            assertEquals(listOf("Returns Bytes sent"), details)
            assertFalse(hasExplicitDescription)
            assertEquals(0, startLine)
        }

        WriteCommandAction.runWriteCommandAction(project) {
            VfsUtil.saveText(header.virtualFile, "/// Sends more\nint send();")
        }
        assertEquals("Sends more", function().summary)

        // Unsaved changes count as well.
        val document = checkNotNull(myFixture.getDocument(header))
        WriteCommandAction.runWriteCommandAction(project) { document.setText("/// Unsaved\nint send();") }
        assertEquals("Unsaved", function().summary)
    }

    fun testExtractionItselfDoesNotReadFiles() {
        myFixture.addFileToProject("net.hpp", "/// Sends data\nint send();")
        myFixture.configureByText("net.cpp", "int send() {\n    return 1;\n}")

        // Runs on the UI thread, where the platform prohibits file access
        val block = support.extractPsiBlocks(myFixture.file, myFixture.editor.document).single()
        assertNull(block.externalDescriptionSource)
    }

    fun testFollowsEditsOfTheDocument() {
        myFixture.configureByText("run.cpp", "void run() {\n    return;\n}")
        assertEquals("run(...)", function().summary)

        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(0, "/// Runs\n") }

        assertEquals("Runs", function().summary)
        val exit = support.findExitPoints(myFixture.file, myFixture.editor.document).single()
        assertEquals(2, exit.line)
        assertEquals(myFixture.editor.document.text.indexOf("return"), exit.offset)
    }

    fun testReturnsTextRangesOfOccurrences() {
        myFixture.configureByText("run.cpp", "int twice(int value) {\n    return value + value;\n}")
        val document = myFixture.editor.document
        val ranges = support.findRelatedOccurrences(myFixture.file, document, document.text.indexOf("value"))

        assertEquals(listOf("value", "value", "value"), ranges.map(document::getText))
    }
}
