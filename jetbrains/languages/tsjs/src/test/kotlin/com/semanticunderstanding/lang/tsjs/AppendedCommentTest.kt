package com.semanticunderstanding.lang.tsjs

import com.intellij.lang.javascript.psi.JSXmlLiteralExpression
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.split.InlineCommentEntry
import com.semanticunderstanding.core.split.InlineCommentExtractor
import com.semanticunderstanding.testing.ParityFixtures
import java.nio.file.Files

/**
 * Verifies the comment pane in and around JSX: a comment added to any line of the golden sources is a comment there,
 * and neither the code nor the text of the page changes.
 */
class AppendedCommentTest : BasePlatformTestCase() {

    private val support = TsJsSemanticLanguageSupport()

    fun testCommentsCanBeAppendedToEveryLineOfferingIt() {
        val sources = ParityFixtures.sources("tsjs").filter { it.toString().endsWith("x") }
        assertEquals(listOf("defaults.tsx", "directives.tsx", "hooks.tsx", "lists.jsx"), sources.map { it.fileName.toString() })
        for (source in sources) {
            val fileName = source.fileName.toString()
            val text = Files.readString(source)
            open(fileName, text)
            val code = codeWithoutComments()
            val lines = text.lines()
            for (line in lines.indices.filter { canAppend(text, it) && !hasComment(text, it) }) {
                val lineStart = lines.take(line).sumOf { it.length + 1 }
                open(fileName, text)
                val syntax = syntaxAt(lineStart + lines[line].trimEnd().length)
                val plan =
                    InlineCommentExtractor.computeCommentEdit(lines[line], lineStart, null, "Appended", syntax)!!
                val edited = text.replaceRange(plan.startOffset, plan.endOffset, plan.replacement)

                open(fileName, edited)
                val place = "$fileName:${line + 1}\n$edited"
                assertNull(place, PsiTreeUtil.findChildOfType(myFixture.file, PsiErrorElement::class.java))
                assertEquals(place, listOf(line), entries(edited).filter { it.text == "Appended" }.map { it.line })
                assertEquals(place, code, codeWithoutComments())
            }
        }
    }

    fun testCommentsInTheMiddleOfTextAreRefused() {
        val text = "const page = <p>\n    Two words\n    or more\n</p>;"
        open("page.tsx", text)
        assertEquals(listOf(true, false, true, true), text.lines().indices.map { canAppend(text, it) })
    }

    private fun open(fileName: String, text: String) {
        myFixture.configureByText(fileName, text)
    }

    private fun syntaxAt(offset: Int): CommentSyntax = support.commentSyntaxAt(myFixture.file, offset)

    private fun canAppend(text: String, line: Int): Boolean =
        InlineCommentExtractor.canAppendComment(text, line, support.commentSyntax, ::syntaxAt)

    /** Whether [line] has a comment, be it one that is not listed in the pane, such as a tool directive. */
    private fun hasComment(text: String, line: Int): Boolean =
        InlineCommentExtractor.hasComment(text, line, support.commentSyntax, ::syntaxAt)

    private fun entries(text: String): List<InlineCommentEntry> =
        InlineCommentExtractor.extract(text, support.commentSyntax, includeStandaloneComments = true, ::syntaxAt)

    /** Everything but comments and white space, plus the text rendered between tags. */
    private fun codeWithoutComments(): String {
        val code = StringBuilder()
        PsiTreeUtil.processElements(myFixture.file) { element ->
            if (element.firstChild == null && element !is PsiComment) code.append(element.text.trim()).append(' ')
            true
        }
        val markup = PsiTreeUtil.findChildrenOfType(myFixture.file, JSXmlLiteralExpression::class.java).size
        return code.replace(Regex("""\{\s*\}"""), "").replace(Regex("\\s+"), " ") + markup
    }
}
