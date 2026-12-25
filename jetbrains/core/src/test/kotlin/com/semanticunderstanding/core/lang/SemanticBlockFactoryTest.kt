package com.semanticunderstanding.core.lang

import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.ExtractedComments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticBlockFactoryTest {

    @Test
    fun clippedLabelsDoNotEndInASpace() {
        assertEquals("a &&", SemanticBlockFactory.compactLabel("a  &&\n  b", 5))
        assertEquals("a && b", SemanticBlockFactory.compactLabel(" a &&\n  b ", 6))
        assertEquals("...", SemanticBlockFactory.compactLabel("  ", 5))
    }

    @Test
    fun clipsLongTextWithoutTearingCharactersApart() {
        assertEquals("abcd", SemanticBlockFactory.ellipsized("abcd", 4))
        assertEquals("abc…", SemanticBlockFactory.ellipsized("abcde", 4))
        assertEquals("ab…", SemanticBlockFactory.ellipsized("ab cde", 4))
        assertEquals("ab…", SemanticBlockFactory.ellipsized("ab😀cd", 4))
        assertEquals("ab😀…", SemanticBlockFactory.ellipsized("ab😀cd", 5))
        assertEquals("ab", SemanticBlockFactory.compactLabel("ab😀cd", 3))
        assertEquals("ab😀", SemanticBlockFactory.compactLabel("ab😀cd", 4))
        assertEquals("ab", SemanticBlockFactory.compactLabel("ab", 3))
    }

    @Test
    fun recordsWhereADescriptionBelowAttributesIs() {
        val attributeFirst = listOf("#[inline]", "/// Adds.", "/// Never overflows.", "fn add() {", "}")
        assertEquals(1..2, docLines(attributeFirst, firstCommentLine = 1))
        val decoratorFirst = listOf("@Input()", "/**", " * Adds.", " */", "add() {", "}")
        assertEquals(1..3, docLines(decoratorFirst, firstCommentLine = 1))
        val nestedComment = listOf("#[inline]", "/** Adds /* a", " * and */ b. */", "fn add() {", "}")
        assertEquals(1..2, docLines(nestedComment, firstCommentLine = 1))
        val commentFirst = listOf("/// Adds.", "fn add() {", "}")
        assertNull(docLines(commentFirst, firstCommentLine = 0))
    }

    @Test
    fun aCommentInsideDescribesTheBlockBelowItOrElseTheOneAroundIt() {
        val nested = block(2, 3, "if").copy(startLine = 1, summary = "Retries.")
        assertEquals(listOf("catch", "Retries."), describe(clause(4), nested, lines = "} catch {|// Retries.|if (a) {|}|}"))
        assertEquals(listOf("Retries.", "if"), describe(clause(5), block(3, 4, "if"), lines = "} catch {|// Retries.||if (a) {|}|}"))
        assertEquals(listOf("Retries.", "if"), describe(clause(5), block(3, 4, "if"), lines = "} catch {|// Retries.|b();|if (a) {|}|}"))

        val lines = listOf("} catch {", "// -----", "// Retries.", "// Once.", "", "}")
        val described = SemanticBlockFactory.describeFromInside(listOf(clause(5)), lines).single()
        assertEquals("Once.", described.description)
        assertEquals(2..3, described.docLineRange)
        assertTrue(described.hasExplicitDescription)
    }

    @Test
    fun aCommentInsideDescribesOnlyOneOfSeveralBlocksOpenedOnTheSameLine() =
        assertEquals(listOf("Runs.", "catch"), describe(clause(4), clause(3), lines = "} catch { run(() -> {|// Runs.|a();|});|}"))

    @Test
    fun blocksSharingThePlaceForTheirCommentWithOtherCodeCannotBeDescribed() {
        fun describable(vararg blocks: SemanticBlock, lines: String): List<Boolean> =
            SemanticBlockFactory.describeFromInside(blocks.toList(), lines.split('|')).map { it.isDescribable }
        assertEquals(listOf(true, false), describable(block(0, 3, "for"), block(0, 2, "if"), lines = "for (;;) if (a) {|b();|}|c();"))
        assertEquals(listOf(false), describable(block(0, 2, "items.map()"), lines = "}, items|.map(a)|.filter(b));"))
        assertEquals(listOf(true, false), describable(clause(3), clause(2), lines = "} catch { run(() -> {|a();|});|}"))
        assertEquals(listOf(true, true), describable(clause(3), block(1, 2, "if"), lines = "} catch {|if (a) {|}|}"))
    }

    @Test
    fun aBlankLineSeparatesADescriptionFromTheBlockOrCommentBelowIt() {
        fun suffix(lines: String, vararg nested: SemanticBlock): String =
            SemanticBlockFactory.describeFromInside(listOf(clause(4), *nested), lines.split('|')).first().insertionSuffix
        assertEquals("\n", suffix("} catch {|if (a) {|}|b();|}", block(1, 2, "if")))
        assertEquals("\n", suffix("} catch {|#[allow(a)]|let b = unsafe {|}|}", block(2, 3, "unsafe")))
        assertEquals("\n", suffix("} catch {|#[allow(a)]|// noinspection A|let b = unsafe {|}", block(3, 4, "unsafe")))
        assertEquals("\n", suffix("} catch {|/* Note */|b();|c();|}"))
        assertEquals("\n", suffix("} catch {|// @step: A|b();|// @end|}"))
        assertEquals("", suffix("} catch {|b();|if (a) {|}|}", block(2, 3, "if")))
        assertEquals("", suffix("} catch {||if (a) {|}|}", block(2, 3, "if")))
    }

    /** Summaries of [blocks] after reading the comments in [lines], which are separated by `|`. */
    private fun describe(vararg blocks: SemanticBlock, lines: String): List<String> =
        SemanticBlockFactory.describeFromInside(blocks.toList(), lines.split('|')).map { it.summary }

    private fun clause(endLine: Int) = block(0, endLine, "catch").copy(insertionLine = 1)

    private fun block(startLine: Int, endLine: Int, summary: String) =
        SemanticBlock(startLine, endLine, summary, "", SemanticBlockKind.CONTROL_FLOW, depth = 0, hasExplicitDescription = false)

    private fun docLines(lines: List<String>, firstCommentLine: Int): IntRange? =
        SemanticBlockFactory.create(
            lines = lines,
            elementStartLine = 0,
            endLine = lines.lastIndex,
            kind = SemanticBlockKind.FUNCTION,
            fallbackSummary = "add",
            template = CommentTemplate.DOC_COMMENT,
            syntax = CommentSyntax.RUST_STYLE,
            comments = { _, _, _ -> ExtractedComments(listOf("Adds."), firstCommentLine) },
        )?.docLineRange
}
