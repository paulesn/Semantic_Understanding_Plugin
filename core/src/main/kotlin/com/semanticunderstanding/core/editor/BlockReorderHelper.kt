package com.semanticunderstanding.core.editor

/**
 * Atomic document replacement plan for reordering a semantic block.
 *
 * @property replaceStartOffset Inclusive start offset in the document.
 * @property replaceEndOffset Exclusive end offset in the document.
 * @property replacementText New slice text replacing `[replaceStartOffset, replaceEndOffset)`.
 * @property newStartLine 0-based start line of the moved block after replacement.
 * @property newEndLine 0-based inclusive end line of the moved block after replacement.
 */
data class BlockMovePlan(
    val replaceStartOffset: Int,
    val replaceEndOffset: Int,
    val replacementText: String,
    val newStartLine: Int,
    val newEndLine: Int,
)

/**
 * Visual vertical bounds and document line span of a collapsed semantic card,
 * used to snap drag-and-drop targets cleanly above or below other collapsed cards.
 */
data class CollapsedCardSpan(
    val startLine: Int,
    val endLine: Int,
    val topY: Int,
    val bottomY: Int,
)

/**
 * Pure, fixture-free planner for drag-and-drop reordering of semantic blocks.
 *
 * Computes a single minimal spanning replacement slice (for atomic single-step undo),
 * normalizes separating blank lines, adjusts leading indentation to match the drop scope,
 * snaps drop targets around other collapsed cards, and remaps collapsed line ranges.
 */
object BlockReorderHelper {

    /**
     * Computes a [BlockMovePlan] moving lines `sourceStartLine..sourceEndLine` to be inserted
     * before 0-based line [targetInsertLine] (where `targetInsertLine == lines.size` means end of file).
     *
     * Returns `null` if the move is a no-op or out of bounds.
     */
    fun computeMovePlan(
        lines: List<String>,
        lineStartOffsets: IntArray,
        lineEndOffsets: IntArray,
        sourceStartLine: Int,
        sourceEndLine: Int,
        targetInsertLine: Int,
        adjustIndentation: Boolean = true,
    ): BlockMovePlan? {
        val lineCount = lines.size
        if (lineCount == 0) return null
        if (sourceStartLine !in 0 until lineCount || sourceEndLine !in sourceStartLine until lineCount) return null
        val clampedTarget = targetInsertLine.coerceIn(0, lineCount)

        // Dropping inside or immediately adjacent to the block's own range is a no-op
        if (clampedTarget in sourceStartLine..(sourceEndLine + 1)) return null

        val rawMovedLines = lines.subList(sourceStartLine, sourceEndLine + 1)
        val movedLines = if (adjustIndentation) {
            val targetIndent = inferTargetIndentation(lines, clampedTarget, sourceStartLine, sourceEndLine)
            reindentBlock(rawMovedLines, targetIndent)
        } else {
            rawMovedLines
        }

        val spanStart: Int
        val spanEnd: Int
        val reordered: List<String>
        val newStartLine: Int

        if (clampedTarget > sourceEndLine + 1) {
            // Moving DOWN
            spanStart = sourceStartLine
            spanEnd = (clampedTarget - 1).coerceAtMost(lineCount - 1)
            val between = lines.subList(sourceEndLine + 1, spanEnd + 1)

            // If the moved block was separated from the following code by a leading blank line,
            // carry that single blank line so it now separates the moved block from the code above it.
            val carryBlank = between.size > 1 &&
                between.first().isBlank() &&
                between.last().isNotBlank() &&
                movedLines.first().isNotBlank()

            if (carryBlank) {
                val trimmedBetween = between.drop(1)
                reordered = trimmedBetween + listOf("") + movedLines
                newStartLine = spanStart + trimmedBetween.size + 1
            } else {
                reordered = between + movedLines
                newStartLine = spanStart + between.size
            }
        } else {
            // Moving UP
            spanStart = clampedTarget
            spanEnd = sourceEndLine
            val between = lines.subList(spanStart, sourceStartLine)

            // If the moved block had a separating blank line immediately above it,
            // carry that blank line below the moved block at its new position.
            val carryBlank = between.size > 1 &&
                between.last().isBlank() &&
                between.first().isNotBlank() &&
                movedLines.last().isNotBlank()

            if (carryBlank) {
                val trimmedBetween = between.dropLast(1)
                reordered = movedLines + listOf("") + trimmedBetween
            } else {
                reordered = movedLines + between
            }
            newStartLine = spanStart
        }

        val newEndLine = newStartLine + movedLines.size - 1
        return BlockMovePlan(
            replaceStartOffset = lineStartOffsets[spanStart],
            replaceEndOffset = lineEndOffsets[spanEnd],
            replacementText = reordered.joinToString("\n"),
            newStartLine = newStartLine,
            newEndLine = newEndLine,
        )
    }

    /**
     * Snaps a raw drop line [rawLineAtY] cleanly above or below any collapsed card whose
     * visual Y-band contains [mouseY], preventing drops from splitting a collapsed card.
     */
    fun resolveSnapTargetLine(
        mouseY: Int,
        rawLineAtY: Int,
        lineCount: Int,
        collapsedCards: List<CollapsedCardSpan>,
    ): Int {
        for (card in collapsedCards) {
            if (mouseY in card.topY..card.bottomY) {
                val midY = (card.topY + card.bottomY) / 2
                return if (mouseY <= midY) {
                    card.startLine.coerceIn(0, lineCount)
                } else {
                    (card.endLine + 1).coerceIn(0, lineCount)
                }
            }
        }
        return rawLineAtY.coerceIn(0, lineCount)
    }

    /**
     * Remaps a set of currently collapsed `(startLine, endLine)` card ranges after moving
     * `sourceStart..sourceEnd` to `newStart..newEnd`, keeping both the moved card and all
     * other collapsed cards collapsed at their updated line positions.
     */
    fun remapCollapsedRangesAfterMove(
        existingRanges: Set<Pair<Int, Int>>,
        sourceStart: Int,
        sourceEnd: Int,
        newStart: Int,
        newEnd: Int,
    ): Set<Pair<Int, Int>> {
        val blockLen = sourceEnd - sourceStart + 1
        val result = mutableSetOf<Pair<Int, Int>>()
        result.add(newStart to newEnd)

        for ((start, end) in existingRanges) {
            if (start == sourceStart && end == sourceEnd) continue
            // Skip nested ranges inside the moved block (the moved block itself stays collapsed)
            if (start >= sourceStart && end <= sourceEnd) continue

            val shifted = if (newStart > sourceStart) {
                // Moved DOWN: blocks between sourceEnd+1 .. newEnd shift UP by blockLen
                if (start > sourceEnd && end <= newEnd) {
                    (start - blockLen) to (end - blockLen)
                } else {
                    start to end
                }
            } else {
                // Moved UP: blocks between newStart .. sourceStart-1 shift DOWN by blockLen
                if (start >= newStart && end < sourceStart) {
                    (start + blockLen) to (end + blockLen)
                } else {
                    start to end
                }
            }
            if (shifted.first >= 0 && shifted.second >= shifted.first) {
                result.add(shifted)
            }
        }
        return result
    }

    /**
     * Infers the destination leading indentation string for a block dropped before [targetInsertLine].
     */
    internal fun inferTargetIndentation(
        lines: List<String>,
        targetInsertLine: Int,
        sourceStartLine: Int,
        sourceEndLine: Int,
    ): String? {
        // 1. Check the line immediately at targetInsertLine (if non-blank and not a closing brace)
        if (targetInsertLine in lines.indices && targetInsertLine !in sourceStartLine..sourceEndLine) {
            val atLine = lines[targetInsertLine]
            val trimmed = atLine.trim()
            if (trimmed.isNotEmpty() && !trimmed.startsWith("}")) {
                return atLine.takeWhile { it == ' ' || it == '\t' }
            }
        }

        // 2. Check the nearest non-blank line above targetInsertLine (skipping the moved block itself)
        var prev = targetInsertLine - 1
        while (prev >= 0) {
            if (prev in sourceStartLine..sourceEndLine) {
                prev = sourceStartLine - 1
                continue
            }
            val prevLine = lines[prev]
            val trimmed = prevLine.trim()
            if (trimmed.isNotEmpty()) {
                val baseIndent = prevLine.takeWhile { it == ' ' || it == '\t' }
                return if (trimmed.endsWith("{")) {
                    val step = if (baseIndent.contains('\t')) "\t" else "    "
                    baseIndent + step
                } else {
                    baseIndent
                }
            }
            prev--
        }
        return null
    }

    /**
     * Re-indents [blockLines] so its minimum common leading indentation becomes [targetIndent],
     * preserving relative inner indentation and leaving blank lines empty.
     */
    internal fun reindentBlock(blockLines: List<String>, targetIndent: String?): List<String> {
        if (targetIndent == null) return blockLines
        val nonBlank = blockLines.filter { it.isNotBlank() }
        if (nonBlank.isEmpty()) return blockLines

        val minIndentLen = nonBlank.minOf { line ->
            line.takeWhile { it == ' ' || it == '\t' }.length
        }
        val currentBaseIndent = nonBlank.first().substring(0, minIndentLen)
        if (currentBaseIndent == targetIndent) return blockLines

        return blockLines.map { line ->
            if (line.isBlank()) {
                ""
            } else {
                val stripCount = minOf(minIndentLen, line.takeWhile { it == ' ' || it == '\t' }.length)
                targetIndent + line.substring(stripCount)
            }
        }
    }
}
