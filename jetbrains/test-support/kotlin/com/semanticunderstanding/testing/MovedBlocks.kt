package com.semanticunderstanding.testing

import com.google.gson.JsonObject
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.editor.BlockMovePlan
import com.semanticunderstanding.core.editor.BlockMovement
import com.semanticunderstanding.core.editor.DropTarget
import com.semanticunderstanding.core.editor.FileTrial
import com.semanticunderstanding.core.editor.MovableSource
import com.semanticunderstanding.core.editor.MoveObstacle
import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.security.MessageDigest

/**
 * Verifies that blocks can be dragged through the golden sources without damaging them.
 *
 * @param parse Creates a file with the given name and text.
 */
class MovedBlocks(
    private val support: SemanticLanguageSupport,
    private val parse: (fileName: String, text: String) -> PsiFile,
) {

    /**
     * Drops each block of the [MoveSamples] everywhere in its file, and on both halves of each other card. No line may get
     * lost, brackets have to stay balanced, comments have to stay with what they describe, and blank lines must not get to
     * the beginning or end of a scope. The rules for moving blocks must be sufficient to keep the code well-formed, without
     * the parser having to refuse anything: VS Code has no more than them.
     */
    fun assertCodeStaysIntact(language: String) {
        var moves = 0
        for (sample in MoveSamples.of(language)) {
            val file = Sample(sample.fileName, sample.text)
            for (block in file.blocks) {
                for (line in 0..file.lines.size) {
                    val target = DropTarget(line, scopeLine = null)
                    val move = BlockMovement.planDrop(file.source, block.startLine..block.endLine, target)
                    if (move !is BlockMovePlan) continue
                    val place = "line ${line + 1}"
                    file.check(block, move, place)
                    if ("${sample.name} $place" != ONLY_REFUSED_BY_PARSER) {
                        assertEquals(file.describe(block, place), move, file.planDrop(block, target))
                    }
                    moves++
                }
                for (card in file.blocks) {
                    for (line in listOf(card.startLine, card.endLine + 1)) {
                        val target = DropTarget(line, scopeLine = card.startLine)
                        val move = BlockMovement.planDrop(file.source, block.startLine..block.endLine, target)
                        if (move is BlockMovePlan) file.check(block, move, "line ${line + 1} next to ${card.summary}")
                    }
                }
            }
        }
        assertTrue("Nothing was moved", moves > 0)
    }

    /**
     * Drops each block of the [MoveSamples] on each other one, and compares what happens with the golden file shared with the
     * VS Code extension, `testdata/parity/moves/<language>.json`. For the lines of each block, it lists a character for each
     * target in the order of their appearance, and a checksum of the resulting texts:
     *
     * - `-`: the block itself
     * - `N`: a block inside of it. This is the only intended difference: such cards are hidden in the one being dragged, but
     *   VS Code lists them in its view and explains why the block cannot be dropped there.
     * - `=`: the block is there already
     * - `*`: the block is moved, before the target if that is above it and behind it otherwise
     * - another letter: the initial of the [MoveObstacle], but `G` for [MoveObstacle.NO_GAP]
     */
    fun assertMatchesGoldenFile(language: String) {
        val actual = JsonObject()
        for (sample in MoveSamples.of(language)) {
            val file = Sample(sample.fileName, sample.text)
            val moves = JsonObject()
            for (block in file.blocks) {
                val results = mutableListOf<String>()
                val outcomes = file.blocks.map { target -> file.dropOn(target, block, results) }.joinToString("")
                val checksum = if (results.isEmpty()) "" else " " + checksumOf(results)
                moves.addProperty("${block.startLine + 1}-${block.endLine + 1}", outcomes + checksum)
            }
            assertFalse("Duplicate name: ${sample.name}", actual.has(sample.name))
            actual.add(sample.name, moves)
        }
        ParityFixtures.assertGolden(ParityFixtures.root().resolve("moves").resolve("$language.json"), actual, "moves in $language")
    }

    /**
     * Drops the block with the given [summary] in front of the 1-based [line] of [text].
     *
     * @return the resulting text or the reason why the block cannot be moved there.
     */
    fun drop(fileName: String, text: String, summary: String, line: Int): String? {
        val file = Sample(fileName, text)
        val block = file.blocks.single { it.summary == summary }
        return when (val outcome = file.planDrop(block, DropTarget(line - 1, scopeLine = null))) {
            is BlockMovePlan -> outcome.applyTo(file.lines).joinToString("\n")
            is MoveObstacle -> outcome.name
            null -> null
        }
    }

    private inner class Sample(private val fileName: String, text: String) {
        val lines = text.lines()
        private val psiFile = parse(fileName, text)
        val blocks = SemanticBlockMerger.mergeBlocks(
            SemanticBlockParser.parse(text, commentSyntax = support.commentSyntax),
            support.extractPsiBlocks(psiFile, checkNotNull(psiFile.viewProvider.document)),
        )
        val source = MovableSource(lines, support.id, support.commentSyntax, blocks)

        fun planDrop(block: SemanticBlock, target: DropTarget) =
            FileTrial(psiFile, support).planDrop(lines, blocks, block.startLine..block.endLine, target)

        /** Drops [block] on [target]. Returns the character described above and adds the resulting text to [results]. */
        fun dropOn(target: SemanticBlock, block: SemanticBlock, results: MutableList<String>): Char {
            if (target == block) return '-'
            if (block.startLine <= target.startLine && target.endLine <= block.endLine) return 'N'
            val isAbove = target.startLine <= block.startLine
            val dropTarget = DropTarget(if (isAbove) target.startLine else target.endLine + 1, target.startLine)
            val outcome = planDrop(block, dropTarget)
            val place = "${if (isAbove) "above" else "below"} ${target.summary}"
            assertEquals(describe(block, place), BlockMovement.planDrop(source, block.startLine..block.endLine, dropTarget), outcome)
            return when (outcome) {
                null -> '='
                MoveObstacle.NO_GAP -> 'G'
                is MoveObstacle -> outcome.name.first()
                is BlockMovePlan -> {
                    check(block, outcome, place)
                    results += outcome.applyTo(lines).joinToString("\n")
                    '*'
                }
            }
        }

        fun describe(block: SemanticBlock, place: String): String =
            "$fileName: ${block.summary} (line ${block.startLine + 1}) moved to $place"

        fun check(block: SemanticBlock, move: BlockMovePlan, place: String) {
            val message = describe(block, place)
            val linesAfter = move.applyTo(lines)
            assertEquals(message, contentOf(lines), contentOf(linesAfter))
            assertEquals(message, linesAfter, move.changesOf(lines).fold(lines) { text, (changed, newLines) ->
                text.take(changed.first) + newLines + text.drop(changed.last + 1)
            })
            for (line in block.startLine..block.endLine) {
                val lineAfter = linesAfter[move.lineAfterMove(line)]
                assertEquals(message, withoutTerminator(lines[line]), withoutTerminator(lineAfter))
            }
            assertEquals(message, lowestDepth(lines), lowestDepth(linesAfter))
            assertEquals(message, stepsOf(lines), stepsOf(linesAfter))
            assertTrue(message, countBlankEdges(linesAfter) <= countBlankEdges(lines))
        }

        /** Number of blank lines at the beginning or end of a scope or file. */
        private fun countBlankEdges(lines: List<String>): Int = lines.indices.count { line ->
            val above = lines.getOrNull(line - 1)?.trim() ?: "{"
            val below = lines.getOrNull(line + 1)?.trim() ?: "}"
            lines[line].isBlank() && (above.takeLast(1) in setOf("{", "(", "[") || below.take(1) in setOf("}", ")", "]"))
        }

        private fun contentOf(lines: List<String>): List<String> =
            lines.map(::withoutTerminator).filter { it.isNotEmpty() }.sorted()

        /** Separators can be exchanged between the items of a list. */
        private fun withoutTerminator(line: String): String = line.trim().replace(TERMINATOR, "")

        private fun lowestDepth(lines: List<String>): Int =
            CommentScanner.scan(lines, support.commentSyntax).joinToString("") { it.code }
                .runningFold(0) { depth, char -> depth + (if (char in "([{") 1 else 0) - (if (char in ")]}") 1 else 0) }
                .min()

        private fun stepsOf(lines: List<String>): List<String> =
            SemanticBlockParser.parse(lines.joinToString("\n"), commentSyntax = support.commentSyntax)
                .map { "${it.summary}\n${it.description}" }.sorted()
    }

    private companion object {
        val TERMINATOR = Regex("""[,;](?=\s*(?://.*)?$)""")

        /** There, both variants of an `if` open a brace, so that the brackets do not tell what is inside of which one. */
        const val ONLY_REFUSED_BY_PARSER = "preprocessor.cpp line 73"

        /** Beginning of the SHA-256 checksum of [texts]. */
        fun checksumOf(texts: List<String>): String =
            MessageDigest.getInstance("SHA-256").digest(texts.joinToString("\n\n").toByteArray())
                .take(CHECKSUM_BYTES).joinToString("") { "%02x".format(it) }

        const val CHECKSUM_BYTES = 4
    }
}
