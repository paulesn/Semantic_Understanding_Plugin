package com.semanticunderstanding.core.blocks

import com.semanticunderstanding.core.lang.CommentSyntax

/**
 * Parses comment-delimited virtual semantic blocks (`@step: ...` / `@end` and
 * optional `region ...` / `endregion`) from source text without altering language scope.
 *
 * Supports language-specific comment syntax via [CommentSyntax] (e.g., `//`, `#`, `{/* ... */}`).
 */
object SemanticBlockParser {

    private val stepBodyRegex = Regex("""^\s*@step(?:\(([^)]+)\))?\s*:\s*(.*)$""")
    private val endStepBodyRegex = Regex("""^\s*@end\b.*$""")
    private val descTagBodyRegex = Regex("""^\s*@desc\s*:\s*(.*)$""")
    private val regionStartBodyRegex = Regex("""^\s*region(?:\s+(.*))?$""")
    private val regionEndBodyRegex = Regex("""^\s*endregion\b.*$""")

    private data class OpenBlock(
        val startLine: Int,
        val summary: String,
        val kind: SemanticBlockKind,
        val depth: Int,
        val isRegion: Boolean,
        val descriptionLines: MutableList<String> = mutableListOf(),
        var collectingDescription: Boolean = true,
    )

    /**
     * Parses [text] into a list of matched [SemanticBlock]s ordered by [SemanticBlock.startLine].
     *
     * Unclosed opening markers and unmatched closing markers are ignored safely.
     *
     * @param text Full source text to scan.
     * @param includeRegions Whether standard `region` / `endregion` comments are included.
     * @param commentSyntax Language comment delimiters used to identify comment lines.
     */
    fun parse(
        text: CharSequence,
        includeRegions: Boolean = true,
        commentSyntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): List<SemanticBlock> {
        val lines = text.split('\n')
        val stack = ArrayDeque<OpenBlock>()
        val completed = mutableListOf<SemanticBlock>()

        for ((lineIndex, rawLine) in lines.withIndex()) {
            val trimmed = rawLine.trimEnd('\r').trim()
            val commentBody = commentSyntax.extractCommentBody(trimmed)

            if (commentBody != null) {
                val stepMatch = stepBodyRegex.matchEntire(commentBody)
                if (stepMatch != null) {
                    stack.lastOrNull()?.collectingDescription = false
                    val kind = SemanticBlockKind.fromTag(stepMatch.groupValues[1].ifBlank { null })
                    val summary = stepMatch.groupValues[2].trim().ifEmpty { "Semantic Step" }
                    stack.addLast(
                        OpenBlock(
                            startLine = lineIndex,
                            summary = summary,
                            kind = kind,
                            depth = stack.size,
                            isRegion = false,
                        )
                    )
                    continue
                }

                if (endStepBodyRegex.matches(commentBody)) {
                    val open = popMatching(stack, isRegion = false) ?: continue
                    if (lineIndex > open.startLine) {
                        completed.add(
                            SemanticBlock(
                                startLine = open.startLine,
                                endLine = lineIndex,
                                summary = open.summary,
                                description = open.descriptionLines.joinToString("\n").trim(),
                                kind = open.kind,
                                depth = open.depth,
                            )
                        )
                    }
                    continue
                }

                if (includeRegions) {
                    val regionMatch = regionStartBodyRegex.matchEntire(commentBody)
                    if (regionMatch != null) {
                        stack.lastOrNull()?.collectingDescription = false
                        val summary = regionMatch.groupValues[1].trim().ifEmpty { "Region" }
                        stack.addLast(
                            OpenBlock(
                                startLine = lineIndex,
                                summary = summary,
                                kind = SemanticBlockKind.REGION,
                                depth = stack.size,
                                isRegion = true,
                                collectingDescription = false,
                            )
                        )
                        continue
                    }

                    if (regionEndBodyRegex.matches(commentBody)) {
                        val open = popMatching(stack, isRegion = true) ?: continue
                        if (lineIndex > open.startLine) {
                            completed.add(
                                SemanticBlock(
                                    startLine = open.startLine,
                                    endLine = lineIndex,
                                    summary = open.summary,
                                    description = open.descriptionLines.joinToString("\n").trim(),
                                    kind = open.kind,
                                    depth = open.depth,
                                )
                            )
                        }
                        continue
                    }
                }
            }

            val top = stack.lastOrNull()
            if (top != null && top.collectingDescription) {
                if (commentBody != null) {
                    val descMatch = descTagBodyRegex.matchEntire(commentBody)
                    val content = if (descMatch != null) {
                        descMatch.groupValues[1].trim()
                    } else {
                        commentBody.trim()
                    }
                    if (content.isNotEmpty()) {
                        top.descriptionLines.add(content)
                    }
                } else {
                    top.collectingDescription = false
                }
            }
        }

        return completed.sortedBy { it.startLine }
    }

    private fun popMatching(stack: ArrayDeque<OpenBlock>, isRegion: Boolean): OpenBlock? {
        if (stack.isEmpty()) return null
        if (stack.last().isRegion == isRegion) {
            return stack.removeLast()
        }
        // If mismatched nesting occurs, unwind to the nearest matching opener if present.
        val matchIndex = stack.indexOfLast { it.isRegion == isRegion }
        if (matchIndex < 0) return null
        while (stack.size - 1 > matchIndex) {
            stack.removeLast()
        }
        return stack.removeLast()
    }
}
