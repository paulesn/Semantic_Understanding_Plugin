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

    @Test
    fun multiLineLiteralsAreNeverMistakenForComments() {
        val python = """
            def load():
                '''Reads the # config.

                # not a comment
                '''
                return parse("#")  # real
        """.trimIndent()
        assertEquals(listOf("5:real"), describe(python, CommentSyntax.HASH_STYLE))

        val script = """
            const page = `
              // not a comment
            `; // real
        """.trimIndent()
        assertEquals(listOf("2:real"), describe(script, CommentSyntax.JS_STYLE))
    }

    @Test
    fun toolDirectivesStayInTheCode() {
        val python = """
            import os  # noqa: F401
            x = f()  # type: ignore[no-untyped-call]
            y = g()  # explained  # noqa
            z = h()  # plain
        """.trimIndent()
        assertEquals(listOf("3:plain"), describe(python, CommentSyntax.HASH_STYLE))

        val script = """
            // eslint-disable-next-line no-console
            console.log(a);
            // @ts-expect-error legacy API
            b(); // NOLINT
            // prettier-ignore
            c(); // plain
        """.trimIndent()
        assertEquals(listOf("5:plain"), describe(script, CommentSyntax.JS_STYLE))
    }

    @Test
    fun pythonShebangAndEncodingLinesAreNotComments() {
        val source = """
            #!/usr/bin/env python3
            # -*- coding: utf-8 -*-
            # Module notes
            #!not a shebang down here
        """.trimIndent()
        assertEquals(listOf("2:Module notes", "3:!not a shebang down here"), describe(source, CommentSyntax.HASH_STYLE))
    }

    @Test
    fun structuralMarkersAreExcludedButProseMentioningThemIsNot() {
        val source = """
            // @step: Load
            // @desc: Reads from disk
            //#region Helpers
            // Region of interest
            // #endregion
            // @end
        """.trimIndent()
        assertEquals(listOf("3:Region of interest"), describe(source, CommentSyntax.JS_STYLE))
    }

    @Test
    fun aCommentStaysOnOneLineInAllLanguages() {
        for (lineBreak in listOf("\n", "\r", "\u0085", "\u2028", "\u2029")) {
            val plan = InlineCommentExtractor.computeCommentEdit("a();", 0, null, "one${lineBreak}two()")!!
            assertEquals("a();  // one two()", applyPlan("a();", 0, plan))
        }
    }

    @Test
    fun editsJsxCommentsWithTheirOwnDelimiters() {
        val line = "  <Header /> {/* old */}"
        val entry = InlineCommentExtractor.extractFromLine(line, 0, 50, CommentSyntax.JS_STYLE)!!
        assertEquals("old", entry.text)

        fun edit(text: String): String = applyPlan(
            line,
            50,
            InlineCommentExtractor.computeCommentEdit(line, 50, entry, text, CommentSyntax.JS_STYLE)!!,
        )
        assertEquals("  <Header /> {/* new * / note */}", edit("new */ note"))
        assertEquals("  <Header />", edit(""))
    }

    @Test
    fun commentsCannotBeAppendedInsideLiteralsOrAfterContinuations() {
        val source = "a = '''\n  text\n'''\nb = 1 + \\\n    2"
        val appendable = source.lines().indices.map { InlineCommentExtractor.canAppendComment(source, it, CommentSyntax.HASH_STYLE) }
        assertEquals(listOf(false, false, true, false, true), appendable)
    }

    @Test
    fun knowsLinesWhoseCommentStaysInTheCode() {
        val source = "a = 1  # noqa\nb = '#'\n# @step: Load\nc = 1  # c"
        assertEquals(listOf("c"), InlineCommentExtractor.extract(source, CommentSyntax.HASH_STYLE, true).map { it.text })
        val commented = (0..4).filter { InlineCommentExtractor.hasComment(source, it, CommentSyntax.HASH_STYLE) }
        assertEquals(listOf(0, 2, 3), commented)
    }

    @Test
    fun delimitersOnlyStartCommentsWhereTheirSyntaxIsInEffect() {
        val source = """
            function skip() {/* nothing */}
            const page = <p>
                Edit // not a comment {/* real */}
                See https://example.com // text
            </p>; // code
        """.trimIndent()
        val markup = source.indexOf("Edit") until source.indexOf("</p>")
        val syntaxAt = { offset: Int -> if (offset in markup) CommentSyntax.JSX_STYLE else CommentSyntax.JS_STYLE }

        val entries = InlineCommentExtractor.extract(source, CommentSyntax.JS_STYLE, syntaxAt = syntaxAt)
        assertEquals(listOf("2:real", "4:code"), entries.map { "${it.line}:${it.text}" })
        assertEquals("{/* real */}", source.substring(entries[0].commentStartOffset, entries[0].commentEndOffset))
    }

    @Test
    fun theSyntaxIsOnlyLookedUpForCandidatesOfMixedLanguages() {
        var lookups = 0
        val syntaxAt = { _: Int -> CommentSyntax.JS_STYLE.also { lookups++ } }
        val source = "a(); // one\nb();\nc(\"// no\");\n"

        assertEquals(1, InlineCommentExtractor.extract(source, CommentSyntax.C_STYLE, syntaxAt = syntaxAt).size)
        assertEquals(0, lookups)
        assertEquals(1, InlineCommentExtractor.extract(source, CommentSyntax.JS_STYLE, syntaxAt = syntaxAt).size)
        assertEquals(1, lookups)
    }

    @Test
    fun commentsNeverChangeRenderedText() {
        val source = "<p>\n  Two words\n  or more\n\n  <b>x</b>\n</p>"
        val syntaxAt = { offset: Int -> if (offset in 3 until source.length) CommentSyntax.JSX_STYLE else CommentSyntax.JS_STYLE }
        val appendable = source.lines().indices.map {
            InlineCommentExtractor.canAppendComment(source, it, CommentSyntax.JS_STYLE, syntaxAt)
        }
        // A comment behind "words" would join it with "or"
        assertEquals(listOf(true, false, true, true, true, true), appendable)

        val line = "  <b>x</b>  "
        val plan = InlineCommentExtractor.computeCommentEdit(line, 0, null, "bold", CommentSyntax.JSX_STYLE)!!
        assertEquals("  <b>x</b>{/* bold */}", applyPlan(line, 0, plan))
    }

    @Test
    fun offsetsAccountForCarriageReturns() {
        val source = "a(); // one\r\nb(); // two\r\n"
        val entries = InlineCommentExtractor.extract(source)
        assertEquals(listOf("// one", "// two"), entries.map { source.substring(it.commentStartOffset, it.commentEndOffset) })
    }

    private fun describe(source: String, syntax: CommentSyntax): List<String> =
        InlineCommentExtractor.extract(source, syntax, includeStandaloneComments = true).map { "${it.line}:${it.text}" }

    private fun applyPlan(lineText: String, lineStartOffset: Int, plan: CommentEditPlan): String {
        val relStart = plan.startOffset - lineStartOffset
        val relEnd = plan.endOffset - lineStartOffset
        return lineText.substring(0, relStart) + plan.replacement + lineText.substring(relEnd)
    }
}
