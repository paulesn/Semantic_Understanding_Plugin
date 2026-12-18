package com.semanticunderstanding.rustrover.blocks

/**
 * Semantic category for a virtual block, used for color-coding and badge display.
 */
enum class SemanticBlockKind(val label: String) {
    STEP("STEP"),
    VALIDATION("VALIDATION"),
    IO("IO"),
    ERROR("ERROR"),
    TRANSFORM("TRANSFORM"),
    REGION("REGION");

    companion object {
        /**
         * Resolves a [SemanticBlockKind] from an optional tag string such as `validation` or `io`.
         * Defaults to [STEP] when the tag is null, blank, or unrecognized.
         */
        fun fromTag(tag: String?): SemanticBlockKind {
            val normalized = tag?.trim()?.uppercase() ?: return STEP
            return entries.firstOrNull { it.name == normalized } ?: STEP
        }
    }
}

/**
 * Represents a parsed comment-delimited virtual semantic block in a source file.
 *
 * @property startLine 0-based inclusive start line index (the opening `@step` / `region` line).
 * @property endLine 0-based inclusive end line index (the closing `@end` / `endregion` line).
 * @property summary Short one-line summary shown on the collapsed card.
 * @property description Optional multi-line description shown on hover.
 * @property kind Semantic category for styling.
 * @property depth 0-based nesting depth within the file.
 */
data class SemanticBlock(
    val startLine: Int,
    val endLine: Int,
    val summary: String,
    val description: String,
    val kind: SemanticBlockKind,
    val depth: Int,
) {
    /** Total number of source lines spanned by this block, inclusive. */
    val lineCount: Int
        get() = (endLine - startLine + 1).coerceAtLeast(1)
}
