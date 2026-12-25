package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.lang.CommentSyntax

/**
 * The file a block is moved in.
 *
 * @property lines Lines without line breaks.
 * @property languageId See [com.semanticunderstanding.core.lang.SemanticLanguageSupport.id].
 * @property blocks All blocks of the file.
 */
class MovableSource(
    val lines: List<String>,
    val languageId: String,
    val syntax: CommentSyntax,
    val blocks: List<SemanticBlock>,
) {
    internal val code = CodeLines(lines, languageId, syntax)

    /** The innermost block around [range] that is larger than it. */
    internal fun blockAround(range: IntRange): SemanticBlock? = blocks
        .filter { it.startLine <= range.first && range.last <= it.endLine && it.lineCount > range.count() }
        .minByOrNull { it.lineCount }

    /**
     * The innermost block around the gap in front of the item starting on [line]. Comments and annotations above an item
     * belong to it, so their blocks do not count.
     */
    internal fun blockAroundGap(line: Int): SemanticBlock? {
        val enclosing = blocks.filter { it.startLine < line && line <= it.endLine }.sortedBy { it.lineCount }
        return enclosing.withIndex().firstOrNull { (index, block) ->
            ScopeLines(this, line..line, enclosing.getOrNull(index + 1)).lineBefore(line) > block.startLine
        }?.value
    }
}
