package com.semanticunderstanding.core.split

import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineCommentExtractorTest {

    @Test
    fun extractsTrailingCommentsWithFoldStartCoveringPrecedingSpaces() {
        val source = """
            fn main() {
                let x = 42;   // answer to everything
                let y = x + 1; // increment
            }
        """.trimIndent()

        val entries = InlineCommentExtractor.extract(source)
        assertEquals(2, entries.size)

        val first = entries[0]
        assertEquals(1, first.line)
        assertEquals("answer to everything", first.text)
        assertFalse(first.isStandalone)
        assertEquals("   // answer to everything", source.substring(first.foldStartOffset, first.commentEndOffset))
        assertEquals("// answer to everything", source.substring(first.commentStartOffset, first.commentEndOffset))

        val second = entries[1]
        assertEquals(2, second.line)
        assertEquals("increment", second.text)
        assertEquals(" // increment", source.substring(second.foldStartOffset, second.commentEndOffset))
    }

    @Test
    fun ignoresSlashesInsideStringsEscapesRawStringsAndCharLiterals() {
        val source = """
            let url = "https://example.com/a//b";
            let escaped = "quote \" // not a comment"; // real comment
            let raw = r#"http://foo // still raw"#; // after raw
            let slash = '/'; // slash char
            fn borrow<'a>(s: &'a str) -> &'a str { s } // lifetime test
        """.trimIndent()

        val entries = InlineCommentExtractor.extract(source)
        assertEquals(4, entries.size)
        assertEquals(1, entries[0].line)
        assertEquals("real comment", entries[0].text)
        assertEquals(2, entries[1].line)
        assertEquals("after raw", entries[1].text)
        assertEquals(3, entries[2].line)
        assertEquals("slash char", entries[2].text)
        assertEquals(4, entries[3].line)
        assertEquals("lifetime test", entries[3].text)
    }

    @Test
    fun ignoresSlashesInsideBlockComments() {
        val source = """
            let a = /* // hidden */ 1; // visible
            let b = /* unclosed // hidden
        """.trimIndent()

        val entries = InlineCommentExtractor.extract(source)
        assertEquals(1, entries.size)
        assertEquals(0, entries[0].line)
        assertEquals("visible", entries[0].text)
    }

    @Test
    fun excludesDocCommentsAndSemanticMarkers() {
        val source = """
            //! module doc
            /// outer doc comment
            // @step(validation): validate input
            let x = 1; // kept trailing
            // @end
            // region helpers
            // endregion
        """.trimIndent()

        val entries = InlineCommentExtractor.extract(source, includeStandaloneComments = true)
        assertEquals(1, entries.size)
        assertEquals(3, entries[0].line)
        assertEquals("kept trailing", entries[0].text)
    }

    @Test
    fun respectsIncludeStandaloneCommentsFlag() {
        val source = """
            // standalone explanation
            let x = 1; // trailing note
        """.trimIndent()

        val defaultEntries = InlineCommentExtractor.extract(source, includeStandaloneComments = false)
        assertEquals(1, defaultEntries.size)
        assertEquals(1, defaultEntries[0].line)
        assertFalse(defaultEntries[0].isStandalone)

        val withStandalone = InlineCommentExtractor.extract(source, includeStandaloneComments = true)
        assertEquals(2, withStandalone.size)
        assertEquals(0, withStandalone[0].line)
        assertTrue(withStandalone[0].isStandalone)
        assertEquals("standalone explanation", withStandalone[0].text)
        assertEquals(1, withStandalone[1].line)
        assertFalse(withStandalone[1].isStandalone)
    }

    @Test
    fun supportsHashCommentSyntax() {
        val source = """
            x = "http://example.com#anchor"  # python comment
            # standalone hash
        """.trimIndent()

        val entries = InlineCommentExtractor.extract(
            text = source,
            syntax = CommentSyntax.HASH_STYLE,
            includeStandaloneComments = false,
        )
        assertEquals(1, entries.size)
        assertEquals("python comment", entries[0].text)
    }

    @Test
    fun computeCommentEditUpdatesReplacesDeletesAndAppends() {
        val lineWithComment = "    let x = 1;  // old note"
        val entry = InlineCommentExtractor.extractFromLine(lineWithComment, 0, 100)
        assertNotNull(entry)

        // Update existing comment
        val updatePlan = InlineCommentExtractor.computeCommentEdit(
            lineText = lineWithComment,
            lineStartOffset = 100,
            entry = entry,
            newCommentText = "new note",
        )
        assertNotNull(updatePlan)
        val updatedLine = applyPlan(lineWithComment, 100, updatePlan!!)
        assertEquals("    let x = 1;  // new note", updatedLine)

        // Clear existing trailing comment removes whitespace + comment
        val deletePlan = InlineCommentExtractor.computeCommentEdit(
            lineText = lineWithComment,
            lineStartOffset = 100,
            entry = entry,
            newCommentText = "   ",
        )
        assertNotNull(deletePlan)
        val deletedLine = applyPlan(lineWithComment, 100, deletePlan!!)
        assertEquals("    let x = 1;", deletedLine)

        // Append new trailing comment on a code line
        val plainLine = "    let y = 2;   "
        val appendPlan = InlineCommentExtractor.computeCommentEdit(
            lineText = plainLine,
            lineStartOffset = 200,
            entry = null,
            newCommentText = "added note",
        )
        assertNotNull(appendPlan)
        val appendedLine = applyPlan(plainLine, 200, appendPlan!!)
        assertEquals("    let y = 2;  // added note", appendedLine)

        // Blank edit on line without comment is a no-op
        val noopPlan = InlineCommentExtractor.computeCommentEdit(
            lineText = plainLine,
            lineStartOffset = 200,
            entry = null,
            newCommentText = "  ",
        )
        assertNull(noopPlan)
    }

    private fun applyPlan(lineText: String, lineStartOffset: Int, plan: CommentEditPlan): String {
        val relStart = plan.startOffset - lineStartOffset
        val relEnd = plan.endOffset - lineStartOffset
        return lineText.substring(0, relStart) + plan.replacement + lineText.substring(relEnd)
    }
}
