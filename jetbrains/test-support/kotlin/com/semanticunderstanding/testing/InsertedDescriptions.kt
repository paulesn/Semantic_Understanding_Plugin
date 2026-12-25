package com.semanticunderstanding.testing

import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.editor.DescriptionPlacement
import com.semanticunderstanding.core.editor.DescriptionPlacement.InsertionPoint
import com.semanticunderstanding.core.editor.FileTrial
import com.semanticunderstanding.core.lang.DescriptionCommentFormatter
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.lang.ToolDirectives
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import java.nio.file.Files

/**
 * Verifies that a description written for any undescribed block of the golden sources ends up as the description of
 * exactly that block, and that the others keep theirs: below `@step` markers, between shared lines, next to existing
 * comments, and inside of bodies. Tool directives have to stay directly above their code.
 *
 * @param parse Creates a file with the given name and text.
 */
class InsertedDescriptions(
    private val support: SemanticLanguageSupport,
    private val parse: (fileName: String, text: String) -> PsiFile,
) {

    /** Describes each undescribed block of `testdata/parity/<language>` in turn and looks for the description. */
    fun assertFoundAgain(language: String) {
        for (source in ParityFixtures.sources(language)) {
            val undescribable = placesIn(source.fileName.toString(), Files.readString(source)).filterValues { it == null }
            assertEquals(source.fileName.toString(), emptyMap<String, Int?>(), undescribable)
        }
    }

    /**
     * Describes each undescribed block of [text] in turn and looks for the description.
     *
     * @return the lines the descriptions were inserted before by the summaries of the blocks, or `null` for blocks that
     *   cannot be described because no comment is possible where they start, or because it would describe other code.
     */
    fun placesIn(fileName: String, text: String): Map<String, Int?> {
        val original = parse(fileName, text)
        val blocks = extract(original)
        return blocks.filter { !it.hasExplicitDescription }.associate { block ->
            val point =
                FileTrial(original, support).findDescriptionPlace(block, block.startLine, text.lines()) as? InsertionPoint
            if (point != null) assertDescribed(original, text, blocks, block, point)
            block.summary to point?.line
        }
    }

    private fun assertDescribed(
        original: PsiFile,
        text: String,
        blocks: List<SemanticBlock>,
        block: SemanticBlock,
        point: InsertionPoint,
    ) {
        val lines = text.lines()
        val described = insertDescription(lines, block, point)
        val file = parse(original.name, described)
        val after = extract(file)
        val found = after.filter { it.summary == SUMMARY }
        val place = "${original.name}:${block.startLine + 1} ${block.summary}\n$described"
        assertFalse(place, point.line > 0 && ToolDirectives.isForCodeBelow(lines[point.line - 1]))
        assertEquals(place, countErrors(original), countErrors(file))
        assertEquals(place, (descriptionsOf(blocks) + "$SUMMARY\n$DETAIL").sorted(), descriptionsOf(after).sorted())
        assertEquals(place, listOf(block.kind), found.map { it.kind })
        assertEquals(place, block.symbolName, found.single().symbolName)
        val firstLine = minOf(block.startLine, point.line) + separatorBefore(point, block, lines).length
        assertEquals(place, firstLine, found.single().startLine)
        assertEquals(place, stepsOf(text), stepsOf(described))
    }

    private fun descriptionsOf(blocks: List<SemanticBlock>): List<String> =
        blocks.filter { it.hasExplicitDescription }.map { "${it.summary}\n${it.description}" }

    /** Summaries and descriptions of the comment-delimited blocks, which must not absorb anything inserted. */
    private fun stepsOf(text: String): List<Pair<String, String>> =
        SemanticBlockParser.parse(text, commentSyntax = support.commentSyntax).map { it.summary to it.description }

    private fun separatorBefore(point: InsertionPoint, block: SemanticBlock, lines: List<String>): String =
        DescriptionPlacement.separatorBefore(point.line, block.commentTemplate, lines, support.commentSyntax)

    private fun insertDescription(lines: List<String>, block: SemanticBlock, point: InsertionPoint): String {
        val syntax = support.commentSyntax
        val separator = separatorBefore(point, block, lines)
        val comment =
            DescriptionCommentFormatter.format(listOf(SUMMARY, DETAIL), point.indent, block.commentTemplate, syntax)
        val inserted = (separator + comment + block.insertionSuffix).removeSuffix("\n").lines()
        return (lines.take(point.line) + inserted + lines.drop(point.line)).joinToString("\n")
    }

    private fun extract(file: PsiFile): List<SemanticBlock> =
        support.extractPsiBlocks(file, checkNotNull(file.viewProvider.document))

    private fun countErrors(file: PsiFile): Int = PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java).size

    private companion object {
        const val SUMMARY = "Inserted summary"
        const val DETAIL = "Inserted detail"
    }
}
