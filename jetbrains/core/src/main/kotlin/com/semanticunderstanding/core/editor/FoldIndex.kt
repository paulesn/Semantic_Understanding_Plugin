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
    private val startLines = HashSet<Int>()

    init {
        editor.foldingModel.allFoldRegions.filter { it.isValid }.forEach(::add)
    }

    /** Registers a [region] created after this index was built. */
    fun add(region: FoldRegion) {
        regionsByOffsets.getOrPut(region.startOffset to region.endOffset) { mutableListOf() }.add(region)
        if (region is CustomFoldRegion) return
        if (region.getUserData(SplitCommentController.SPLIT_COMMENT_FOLD_KEY) == true) return
        val (startLine, endLine) = region.liveLines()
        // The gutter has no arrow for the others
        if (startLine == endLine) return
        startLinesByEndLine.getOrPut(endLine) { mutableSetOf() }.add(startLine)
        startLines.add(startLine)
    }

    /** Whether any region spans exactly these offsets. */
    fun contains(startOffset: Int, endOffset: Int): Boolean =
        regionsByOffsets[startOffset to endOffset]?.any { it.isValid } == true

    /** Whether a standard fold starts on [line] and ends on a later one. */
    fun hasFoldStartingAt(line: Int): Boolean = line in startLines

    /**
     * The lines on which standard folds start that end on [endLine], a later one. Those whose arrow in the gutter is hidden
     * are left out: a line has only one, which marks the end of a preceding fold if that is not longer.
     */
    fun startLinesOfFoldsEndingAt(endLine: Int): List<Int> = startLinesByEndLine[endLine].orEmpty().filter { startLine ->
        startLinesByEndLine[startLine].orEmpty().none { startLine - it <= endLine - startLine }
    }
}
