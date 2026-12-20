package com.semanticunderstanding.core.blocks

/**
 * Language-agnostic helpers for merging virtual and PSI semantic blocks and splitting
 * raw comment lines into a one-line summary and multi-line hover description.
 */
object SemanticBlockMerger {

    /**
     * Merges virtual comment-delimited blocks with language PSI blocks, preferring virtual blocks
     * when both cover the exact same `(startLine, endLine)` range.
     */
    fun mergeBlocks(
        virtualBlocks: List<SemanticBlock>,
        psiBlocks: List<SemanticBlock>,
    ): List<SemanticBlock> {
        val occupiedRanges = virtualBlocks.mapTo(mutableSetOf()) { it.startLine to it.endLine }
        val filteredPsi = psiBlocks.filter { (it.startLine to it.endLine) !in occupiedRanges }
        return (virtualBlocks + filteredPsi).sortedWith(compareBy({ it.startLine }, { -it.endLine }))
    }

    /**
     * Splits raw comment lines into a one-line `summary` and an optional multi-line `description`.
     */
    fun splitSummaryAndDescription(commentLines: List<String>): Pair<String, String> {
        val cleaned = commentLines.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return "" to ""
        val summary = cleaned.first()
        val description = cleaned.drop(1).joinToString("\n")
        return summary to description
    }
}
