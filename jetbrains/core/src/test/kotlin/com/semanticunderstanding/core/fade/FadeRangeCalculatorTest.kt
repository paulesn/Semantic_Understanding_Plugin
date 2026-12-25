package com.semanticunderstanding.core.fade

import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.testing.FakeLanguageSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.awt.Color

/**
 * Unit tests for [FadeRangeCalculator] and [ReservedWords].
 */
class FadeRangeCalculatorTest {

    private val source = source(
        """
        // Sums the order.
        // Skips refunds.
        fn total(items) {
            let sum = 0; // sum of items
            // @step: Add up
            // Refunds are ignored.
            sum = sum + items;
            log("sum");
            // @end
            return sum;
        }

        fn other(sum) {
            return sum + total(1);
        }
        """,
    )

    @Test
    fun `identifier is found at both ends but not in comments, numbers, or keywords`() {
        assertEquals("total", identifierAt(source, "total(items)"))
        assertEquals("total", identifierAt(source, "(items) {"))
        assertNull(identifierAt(source, "order."))
        assertNull(identifierAt(source, "0;"))
        assertNull(identifierAt(source, "    let"))
        assertNull(identifierAt(source("fn main() {}", languageId = "rust"), "fn main"))
        assertEquals("self", identifierAt(source("fn f(self) {}", languageId = "rust"), "self)"))
        assertEquals("name", identifierAt(source("log(\"Hi \$name\")"), "\$name"))
        assertEquals("\$el", identifierAt(source("\$el.show()"), "\$el"))
    }

    @Test
    fun `name occurrences stay inside the function and skip comments, strings, and longer words`() {
        val sample = source("fn f(sum) {\n    summary = sum;\n    \"sum\"; // sum\n}\nsum;")
        assertEquals(listOf(0, 1), nameOccurrenceLines(sample, "sum)"))
        assertEquals(listOf(3, 6, 6, 9), nameOccurrenceLines(source, "sum = 0"))
    }

    @Test
    fun `outside of functions the whole file is searched by name`() {
        val sample = source("LIMIT = 3;\nfn f() {\n    return LIMIT;\n}")
        assertEquals(listOf(0, 2), nameOccurrenceLines(sample, "LIMIT ="))
    }

    @Test
    fun `a declared function name is searched in the whole file`() {
        assertEquals(listOf(2, 13), nameOccurrenceLines(source, "total(items)"))
    }

    @Test
    fun `words inside strings have no name occurrences`() {
        assertEquals(emptyList<Int>(), nameOccurrenceLines(source, "sum\")"))
    }

    @Test
    fun `occurrences bring in the headers of enclosing declarations only`() {
        val identifier = FadeRangeCalculator.identifierAt(source, source.text.indexOf("sum = 0"))!!
        val occurrences = FadeRangeCalculator.occurrencesByName(source, identifier)
        assertEquals(sortedSetOf(2, 3, 6, 9), FadeRangeCalculator.linesRelatedToOccurrences(source, occurrences))
    }

    @Test
    fun `multi-line headers are covered completely, annotations and comments are not`() {
        val lines = """
            /** Loads. */
            @Transactional
            public Order load(
                String id,
                boolean strict
            ) {
                return null;
            }
        """.trimIndent()
        val block = block(
            startLine = 0,
            endLine = 7,
            annotationTargetLine = 1,
            header = "public Order load( String id, boolean strict )",
        )
        val multiLine = FadeSource(lines, listOf(block), CommentSyntax.JVM_STYLE)

        assertEquals(2..5, FadeRangeCalculator.headerLines(multiLine, block))
        assertEquals(1..1, FadeRangeCalculator.headerLines(multiLine, block.copy(header = null)))
        assertEquals(1..1, FadeRangeCalculator.headerLines(multiLine, block.copy(header = "not in the text")))
    }

    @Test
    fun `header is found behind an annotation on the same line`() {
        val text = "@Override public void run() {\n}"
        val block = block(startLine = 0, endLine = 1, header = "public void run()")
        assertEquals(0..0, FadeRangeCalculator.headerLines(FadeSource(text, listOf(block), CommentSyntax.C_STYLE), block))
    }

    @Test
    fun `block head covers comments, header, step description, and end marker`() {
        fun headAt(line: Int) = FadeRangeCalculator.blockWithHeadAt(source, line)?.let { it.startLine..it.endLine }

        assertEquals(0..10, headAt(0))
        assertEquals(0..10, headAt(1))
        assertEquals(0..10, headAt(2))
        assertNull(headAt(3))
        assertEquals(4..8, headAt(4))
        assertEquals(4..8, headAt(5))
        assertNull(headAt(6))
        assertEquals(4..8, headAt(8))
        assertNull(headAt(10))
        assertNull(headAt(11))
        assertEquals(12..14, headAt(12))
    }

    @Test
    fun `docstring lines inside a block belong to its head`() {
        val text = "def load():\n    \"\"\"Loads.\"\"\"\n    return 1"
        val block = block(startLine = 0, endLine = 2, header = "def load()").copy(docLineRange = 1..1)
        val python = FadeSource(text, listOf(block), CommentSyntax.HASH_STYLE)
        assertEquals(block, FadeRangeCalculator.blockWithHeadAt(python, 1))
        assertNull(FadeRangeCalculator.blockWithHeadAt(python, 2))
    }

    @Test
    fun `of blocks starting on the same line the longest is focused`() {
        val outer = block(startLine = 0, endLine = 3)
        val inner = block(startLine = 0, endLine = 2)
        val nested = FadeSource("a {\n b\n }\n}", listOf(inner, outer), CommentSyntax.C_STYLE)
        assertEquals(outer, FadeRangeCalculator.blockWithHeadAt(nested, 0))
    }

    @Test
    fun `faded ranges are the contiguous gaps between related lines`() {
        assertEquals(listOf(0..1, 3..4, 7..9), FadeRangeCalculator.fadedLineRanges(sortedSetOf(2, 5, 6), 10))
        assertEquals(listOf(1..4), FadeRangeCalculator.fadedLineRanges(sortedSetOf(0, 5), 6))
        assertEquals(emptyList<IntRange>(), FadeRangeCalculator.fadedLineRanges(sortedSetOf(0, 1), 2))
        assertEquals(emptyList<IntRange>(), FadeRangeCalculator.fadedLineRanges(sortedSetOf(), 5))
    }

    @Test
    fun `faded color keeps the given share of contrast`() {
        val black = Color(0, 0, 0)
        val white = Color(255, 255, 255)
        assertEquals(Color(166, 166, 166), FadeRangeCalculator.fadedColor(black, white, 35))
        assertEquals(Color(89, 89, 89), FadeRangeCalculator.fadedColor(white, black, 35))
    }

    private fun source(text: String, languageId: String? = null): FadeSource {
        val source = text.trimIndent()
        val blocks = SemanticBlockMerger.mergeBlocks(
            SemanticBlockParser.parse(source),
            FakeLanguageSupport.functionBlocks(source.split('\n')),
        )
        return FadeSource(source, blocks, CommentSyntax.C_STYLE, languageId)
    }

    private fun identifierAt(source: FadeSource, anchor: String): String? =
        FadeRangeCalculator.identifierAt(source, source.text.indexOf(anchor))?.subSequence(source.text)?.toString()

    private fun nameOccurrenceLines(source: FadeSource, anchor: String): List<Int> {
        val word = FadeRangeCalculator.wordAt(source.text, source.text.indexOf(anchor))!!
        return FadeRangeCalculator.occurrencesByName(source, word).map { source.lineOf(it.startOffset) }
    }

    private fun block(
        startLine: Int,
        endLine: Int,
        annotationTargetLine: Int = startLine,
        header: String? = null,
    ) = SemanticBlock(
        startLine = startLine,
        endLine = endLine,
        summary = "block",
        description = "",
        kind = SemanticBlockKind.FUNCTION,
        depth = 0,
        annotationTargetLine = annotationTargetLine,
        commentTemplate = CommentTemplate.LINE_COMMENT,
        header = header,
    )
}
