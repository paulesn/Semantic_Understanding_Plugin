package com.semanticunderstanding.core.split

import com.semanticunderstanding.core.lang.CommentSyntax

/**
 * String- and literal-safe scanner that extracts trailing (and optionally standalone)
 * single-line comments for the Split-View Comment Pane, while excluding doc comments
 * (`///`, `//!`) and semantic block markers (`@step`, `@end`, `region`, `endregion`).
 */
object InlineCommentExtractor {

    /**
     * Scans [text] line-by-line and returns all extractable [InlineCommentEntry] items
     * in ascending line order.
     *
     * @param text Full document text.
     * @param syntax Comment delimiter syntax for the active language.
     * @param includeStandaloneComments When `true`, standalone comment-only lines are included
     *   in addition to trailing inline comments.
     */
    fun extract(
        text: CharSequence,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
        includeStandaloneComments: Boolean = false,
    ): List<InlineCommentEntry> {
        if (text.isEmpty() || syntax.linePrefix.isEmpty()) return emptyList()

        val result = mutableListOf<InlineCommentEntry>()
        val len = text.length
        var lineIndex = 0
        var lineStart = 0

        while (lineStart <= len) {
            var lineEnd = lineStart
            while (lineEnd < len && text[lineEnd] != '\n') {
                lineEnd++
            }
            val effectiveEnd = if (lineEnd > lineStart && text[lineEnd - 1] == '\r') lineEnd - 1 else lineEnd
            val lineText = text.subSequence(lineStart, effectiveEnd).toString()

            extractFromLine(
                lineText = lineText,
                lineIndex = lineIndex,
                lineStartOffset = lineStart,
                syntax = syntax,
                includeStandaloneComments = includeStandaloneComments,
            )?.let { result.add(it) }

            if (lineEnd >= len) break
            lineStart = lineEnd + 1
            lineIndex++
        }

        return result
    }

    /**
     * Extracts a single [InlineCommentEntry] from [lineText], or returns `null` if the line
     * has no eligible comment.
     */
    fun extractFromLine(
        lineText: String,
        lineIndex: Int,
        lineStartOffset: Int,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
        includeStandaloneComments: Boolean = false,
    ): InlineCommentEntry? {
        val commentCol = findCommentStartColumn(lineText, syntax) ?: return null
        val commentEndCol = lineText.length
        val rawComment = lineText.substring(commentCol, commentEndCol)

        // Exclude Rust / C-style outer (///) and inner (//!) doc comments.
        if (syntax.linePrefix == "//") {
            if (rawComment.startsWith("///") || rawComment.startsWith("//!")) {
                return null
            }
        }

        val body = syntax.extractCommentBody(rawComment)?.trim() ?: return null
        if (isSemanticMarker(body)) return null

        val isStandalone = (0 until commentCol).all { lineText[it] == ' ' || lineText[it] == '\t' }
        if (isStandalone && !includeStandaloneComments) return null

        val foldStartCol = if (isStandalone) {
            commentCol
        } else {
            var ws = commentCol
            while (ws > 0 && (lineText[ws - 1] == ' ' || lineText[ws - 1] == '\t')) {
                ws--
            }
            ws
        }

        return InlineCommentEntry(
            line = lineIndex,
            foldStartOffset = lineStartOffset + foldStartCol,
            commentStartOffset = lineStartOffset + commentCol,
            commentEndOffset = lineStartOffset + commentEndCol,
            text = body,
            isStandalone = isStandalone,
        )
    }

    /**
     * Computes a [CommentEditPlan] to update, delete, or append a comment on a line.
     *
     * - If [entry] is non-null and [newCommentText] is blank: removes the trailing comment
     *   (including preceding whitespace) or clears a standalone comment.
     * - If [entry] is non-null and [newCommentText] is non-blank: replaces the comment body in place.
     * - If [entry] is null and [newCommentText] is non-blank: appends a new trailing comment.
     * - If [entry] is null and [newCommentText] is blank: returns `null` (no-op).
     */
    fun computeCommentEdit(
        lineText: String,
        lineStartOffset: Int,
        entry: InlineCommentEntry?,
        newCommentText: String,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): CommentEditPlan? {
        val cleaned = newCommentText.replace('\r', ' ').replace('\n', ' ').trim()

        if (entry != null) {
            return if (cleaned.isEmpty()) {
                val start = if (entry.isStandalone) entry.commentStartOffset else entry.foldStartOffset
                CommentEditPlan(
                    startOffset = start,
                    endOffset = entry.commentEndOffset,
                    replacement = "",
                )
            } else {
                CommentEditPlan(
                    startOffset = entry.commentStartOffset,
                    endOffset = entry.commentEndOffset,
                    replacement = formatComment(cleaned, syntax),
                )
            }
        }

        if (cleaned.isEmpty()) return null

        val trimmedEnd = lineText.trimEnd(' ', '\t')
        val formatted = formatComment(cleaned, syntax)
        return if (trimmedEnd.isEmpty()) {
            CommentEditPlan(
                startOffset = lineStartOffset + lineText.length,
                endOffset = lineStartOffset + lineText.length,
                replacement = formatted,
            )
        } else {
            CommentEditPlan(
                startOffset = lineStartOffset + trimmedEnd.length,
                endOffset = lineStartOffset + lineText.length,
                replacement = "  $formatted",
            )
        }
    }

    /**
     * Formats [body] with [syntax]'s line prefix and optional suffix.
     */
    fun formatComment(body: String, syntax: CommentSyntax = CommentSyntax.C_STYLE): String {
        return if (syntax.lineSuffix.isEmpty()) {
            "${syntax.linePrefix} $body"
        } else {
            "${syntax.linePrefix} $body ${syntax.lineSuffix}"
        }
    }

    /**
     * Finds the 0-based column where an unquoted line comment begins on [line],
     * skipping over string literals, Rust raw strings (`r#"..."#`), char literals (`'/'`),
     * and inline block comments (`/* ... */`).
     */
    internal fun findCommentStartColumn(line: String, syntax: CommentSyntax): Int? {
        val prefix = syntax.linePrefix
        val len = line.length
        var i = 0

        while (i < len) {
            val c = line[i]

            // Check for Rust raw string literal: r"...", r#"..."#, br#"..."#, cr#"..."#
            if (c == 'r' && isRawStringStart(line, i)) {
                val rawEnd = skipRustRawString(line, i)
                if (rawEnd < 0) return null // Unclosed raw string spans beyond this line
                i = rawEnd
                continue
            }

            // Double-quoted string literal
            if (c == '"') {
                i++
                while (i < len) {
                    if (line[i] == '\\') {
                        i += 2
                    } else if (line[i] == '"') {
                        i++
                        break
                    } else {
                        i++
                    }
                }
                continue
            }

            // Character literal ('a', '\'', '\x41', '\u{1F600}') while avoiding Rust lifetimes ('a, 'static)
            if (c == '\'') {
                val charEnd = trySkipCharLiteral(line, i)
                if (charEnd > i) {
                    i = charEnd
                    continue
                }
            }

            // C-style inline block comment /* ... */
            if (syntax.linePrefix == "//" && c == '/' && i + 1 < len && line[i + 1] == '*') {
                val closeIdx = line.indexOf("*/", i + 2)
                if (closeIdx < 0) return null
                i = closeIdx + 2
                continue
            }

            // Check for comment prefix match
            if (line.startsWith(prefix, i)) {
                if (syntax.lineSuffix.isEmpty() || line.trimEnd().endsWith(syntax.lineSuffix)) {
                    return i
                }
            }

            i++
        }

        return null
    }

    private fun isRawStringStart(line: String, index: Int): Boolean {
        // Must not be part of an identifier (except optional leading 'b' or 'c' for br"..." / cr"...")
        if (index > 0) {
            val prev = line[index - 1]
            val isByteOrCStr = (prev == 'b' || prev == 'c') &&
                (index == 1 || (!line[index - 2].isLetterOrDigit() && line[index - 2] != '_'))
            if (!isByteOrCStr && (prev.isLetterOrDigit() || prev == '_')) {
                return false
            }
        }
        var j = index + 1
        while (j < line.length && line[j] == '#') {
            j++
        }
        return j < line.length && line[j] == '"'
    }

    private fun skipRustRawString(line: String, start: Int): Int {
        var j = start + 1
        var hashes = 0
        while (j < line.length && line[j] == '#') {
            hashes++
            j++
        }
        if (j >= line.length || line[j] != '"') return start + 1
        j++ // skip opening quote

        while (j < line.length) {
            if (line[j] == '"') {
                var matched = 0
                while (matched < hashes && j + 1 + matched < line.length && line[j + 1 + matched] == '#') {
                    matched++
                }
                if (matched == hashes) {
                    return j + 1 + hashes
                }
            }
            j++
        }
        return -1 // Multi-line raw string continues past end of line
    }

    private fun trySkipCharLiteral(line: String, start: Int): Int {
        val len = line.length
        if (start + 2 >= len) return start
        if (line[start + 1] == '\\') {
            // Escaped char literal: '\n', '\'', '\x7f', '\u{...}'
            var j = start + 2
            while (j < len && j <= start + 12) {
                if (line[j] == '\'') return j + 1
                j++
            }
            return start
        }
        // Single unescaped char literal: 'a', '/', '"'
        return if (line[start + 2] == '\'') start + 3 else start
    }

    private fun isSemanticMarker(trimmedBody: String): Boolean {
        val lower = trimmedBody.lowercase()
        return lower.startsWith("@step") ||
            lower == "@end" ||
            lower.startsWith("@end ") ||
            lower == "region" ||
            lower.startsWith("region ") ||
            lower == "endregion" ||
            lower.startsWith("endregion ")
    }
}
