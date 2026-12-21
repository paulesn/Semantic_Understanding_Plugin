package com.semanticunderstanding.core.split

/**
 * Represents a single line comment extracted from a document for display in the
 * Split-View Comment Pane.
 *
 * @property line 0-based document line number containing this comment.
 * @property foldStartOffset Absolute document offset where the main-editor fold should start
 *   (includes preceding horizontal whitespace on trailing comments so folding leaves no gap).
 * @property commentStartOffset Absolute document offset where the comment delimiter (e.g. `//`) starts.
 * @property commentEndOffset Absolute document offset of the end of the comment (line end).
 * @property text Trimmed comment body text with delimiters stripped.
 * @property isStandalone `true` when the line contains only whitespace before the comment delimiter.
 */
data class InlineCommentEntry(
    val line: Int,
    val foldStartOffset: Int,
    val commentStartOffset: Int,
    val commentEndOffset: Int,
    val text: String,
    val isStandalone: Boolean,
)

/**
 * Pure edit instruction describing a single document replacement needed to update,
 * delete, or append an inline comment from the Split-View Comment Pane.
 *
 * @property startOffset Inclusive start offset in the document.
 * @property endOffset Exclusive end offset in the document.
 * @property replacement Replacement text to insert between [startOffset] and [endOffset].
 */
data class CommentEditPlan(
    val startOffset: Int,
    val endOffset: Int,
    val replacement: String,
)
