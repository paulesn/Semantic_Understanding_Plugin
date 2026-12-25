package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.FoldRegion
import com.semanticunderstanding.core.split.SplitCommentController

/**
 * The inclusive 0-based `(startLine, endLine)` currently covered by this region, which moves along with edits
 * above it.
 */
internal fun FoldRegion.liveLines(): Pair<Int, Int> {
    val document = editor.document
    return document.getLineNumber(startOffset) to
        document.getLineNumber((endOffset - 1).coerceAtLeast(startOffset))
}

/**
 * Lookup tables over an editor's fold regions, valid for one batch of folding operations.
 *
 * Querying the folding model once per block would copy and scan all of its regions each time.
 */
internal class FoldIndex(private val editor: Editor) {

    private val regionsByOffsets = HashMap<Pair<Int, Int>, MutableList<FoldRegion>>()
    private val startLinesByEndLine = HashMap<Int, MutableSet<Int>>()

    init {
        editor.foldingModel.allFoldRegions.filter { it.isValid }.forEach(::add)
    }

    /** Registers a [region] created after this index was built. */
    fun add(region: FoldRegion) {
        regionsByOffsets.getOrPut(region.startOffset to region.endOffset) { mutableListOf() }.add(region)
        if (region is CustomFoldRegion) return
        if (region.getUserData(SplitCommentController.SPLIT_COMMENT_FOLD_KEY) == true) return
        val (startLine, endLine) = region.liveLines()
        startLinesByEndLine.getOrPut(endLine) { mutableSetOf() }.add(startLine)
    }

    /** Whether any region spans exactly these offsets. */
    fun contains(startOffset: Int, endOffset: Int): Boolean =
        regionsByOffsets[startOffset to endOffset]?.any { it.isValid } == true

    /** Whether a standard fold starting on one of [startLines] ends on [endLine]. */
    fun hasFoldEndingAt(endLine: Int, startLines: IntRange): Boolean =
        startLinesByEndLine[endLine]?.any { it in startLines } == true
}
