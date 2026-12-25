package com.semanticunderstanding.core.blocks

import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.LineContext
import com.semanticunderstanding.core.lang.ToolDirectives

/**
 * Parses comment-delimited virtual semantic blocks (`@step: ...` / `@end` and
 * optional `region ...` / `endregion`) from source text without altering language scope.
 *
 * Supports language-specific comment syntax via [CommentSyntax] (e.g., `//`, `#`, `{/* ... */}`), including
 * its alternates. Markers inside multi-line strings and block comments are ignored.
 */
object SemanticBlockParser {

    private val stepBodyRegex = Regex("""^\s*@step(?:\(([^)]+)\))?\s*:\s*(.*)$""")
    private val endStepBodyRegex = Regex("""^\s*@end\b.*$""")
    private val descTagBodyRegex = Regex("""^\s*@desc\s*:\s*(.*)$""")
    private val regionStartBodyRegex = Regex("""^\s*#?region(?:\s+(.*))?$""")
    private val regionEndBodyRegex = Regex("""^\s*#?endregion\b.*$""")
    private val markerRegexes =
        listOf(stepBodyRegex, descTagBodyRegex, endStepBodyRegex, regionStartBodyRegex, regionEndBodyRegex)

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
     * Returns `true` when [commentBody] (delimiters stripped) structures a virtual block (`@step`, `@desc`,
     * `@end`, `region`, `endregion`) and thus never describes the code next to it.
     */
    fun isMarker(commentBody: String): Boolean =
        markerRegexes.any { it.matches(commentBody) }

    /**
     * Returns `true` when the comment lines directly below a comment with [commentBody] continue the description of
     * a virtual block (`@step`, `@desc`) and thus do not describe the code following them.
     */
    fun opensDescription(commentBody: String): Boolean =
        commentBody.startsWith("@step") || commentBody.startsWith("@desc")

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
        val lines = text.split('\n').map { it.removeSuffix("\r") }
        val scanned = CommentScanner.scan(lines, commentSyntax)
        val stack = ArrayDeque<OpenBlock>()
        val completed = mutableListOf<SemanticBlock>()

        for ((lineIndex, rawLine) in lines.withIndex()) {
            val trimmed = rawLine.trim()
            val commentBody = if (scanned[lineIndex].start == LineContext.CODE) {
                commentSyntax.extractCommentBody(trimmed)
            } else {
                null
            }

            if (commentBody != null) {
                val stepMatch = stepBodyRegex.matchEntire(commentBody)
                // Push a new step block onto the stack when a step comment opening marker is matched. Blank tags fall back to a default kind, empty summaries default to "Semantic Step", and any open block stops collecting description lines.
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

                // Close the matching non-region step block and record it as a completed SemanticBlock. Blocks are skipped if no open step matches or if the closing marker sits on the same line as the opener.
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

                // Tracks region marker comments as nested semantic blocks when regions are enabled.
                // Opening markers push a REGION block and stop parent description collection; closing markers pop it and record completed regions, skipping same-line opens.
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
            // Collect description lines into the top open semantic block while its description flag is active.
            // Strips desc-tag prefixes from comment bodies and appends non-empty content; the first line that is
            // not prose (code, a tool directive, or the next declaration's doc comment) disables collection.
            if (top != null && top.collectingDescription) {
                val descMatch = commentBody?.let(descTagBodyRegex::matchEntire)
                if (commentBody != null && (descMatch != null || isProse(trimmed, commentBody))) {
                    val content = descMatch?.groupValues?.get(1)?.trim() ?: commentBody.trim()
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

    /**
     * Whether a comment line can continue the open step's description. `///` and `//!` document the following
     * declaration (or the enclosing module), markers and tool directives describe nothing.
     */
    private fun isProse(trimmedLine: String, commentBody: String): Boolean =
        !trimmedLine.startsWith("///") &&
            !trimmedLine.startsWith("//!") &&
            !isMarker(commentBody) &&
            !ToolDirectives.matches(commentBody)

    /**
     * Pop the matching opener for a closing tag, unwinding mismatched nesting.
     * If the stack's last element matches the requested kind (region vs. regular), it is removed directly; otherwise the stack is trimmed down to the nearest matching opener. Returns null when no matching opener exists.
     */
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
