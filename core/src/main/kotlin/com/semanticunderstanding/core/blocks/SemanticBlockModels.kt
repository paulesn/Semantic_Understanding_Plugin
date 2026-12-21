package com.semanticunderstanding.core.blocks

/**
 * Semantic category for a virtual or language PSI block, used for color-coding and badge display.
 */
enum class SemanticBlockKind(val label: String) {
    STEP("STEP"),
    VALIDATION("VALIDATION"),
    IO("IO"),
    ERROR("ERROR"),
    TRANSFORM("TRANSFORM"),
    REGION("REGION"),
    FUNCTION("FN"),
    IMPL("IMPL"),
    TYPE("TYPE"),
    CONTROL_FLOW("FLOW"),
    LOOP("LOOP"),
    CLOSURE("CLOSURE"),
    ASYNC("ASYNC"),
    RESOURCE("RESOURCE"),
    PREPROCESSOR("PREPROC"),
    DSL("DSL");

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
 * Comment syntax used when inserting a new description via "Add yourself" or LLM generation.
 */
enum class CommentTemplate(val prefix: String) {
    DOC_COMMENT("/// "),
    LINE_COMMENT("// "),
    HASH_COMMENT("# "),
    BLOCK_DOC_LINE(" * "),
}

/**
 * Represents a foldable semantic block (comment-delimited or language PSI) in a source file.
 *
 * @property startLine 0-based inclusive start line index.
 * @property endLine 0-based inclusive end line index.
 * @property summary Short one-line summary shown on the collapsed card.
 * @property description Optional multi-line description shown on hover.
 * @property kind Semantic category for styling.
 * @property depth 0-based nesting depth within the file.
 * @property hasExplicitDescription Whether an explicit comment/doc description was found.
 * @property annotationTargetLine 0-based line where a new comment should be inserted.
 * @property commentTemplate Comment prefix to insert for unannotated blocks.
 * @property badges Optional compact metadata badges (e.g., dispatcher, hook deps, decorator names).
 * @property annotationIcons Optional icon keys representing annotations/attributes relevant to this block.
 * @property header Optional declaration header/signature (e.g., `pub fn foo(x: i32) -> bool`, `pub struct Config`)
 *   rendered on line 1 of two-line structural cards so symbol names remain visible when folded.
 * @property symbolName Optional identifier name (e.g., `foo`, `Config`) highlighted within [header].
 * @property freshness Whether the block's description matches its current implementation.
 */
data class SemanticBlock(
    val startLine: Int,
    val endLine: Int,
    val summary: String,
    val description: String,
    val kind: SemanticBlockKind,
    val depth: Int,
    val hasExplicitDescription: Boolean = true,
    val annotationTargetLine: Int = startLine,
    val commentTemplate: CommentTemplate = CommentTemplate.LINE_COMMENT,
    val badges: List<String> = emptyList(),
    val rawAnnotations: List<String> = emptyList(),
    val annotationIcons: List<String> = emptyList(),
    val header: String? = null,
    val symbolName: String? = null,
    val freshness: com.semanticunderstanding.core.freshness.FreshnessStatus =
        com.semanticunderstanding.core.freshness.FreshnessStatus.UNKNOWN,
) {
    /** Total number of source lines spanned by this block, inclusive. */
    val lineCount: Int
        get() = (endLine - startLine + 1).coerceAtLeast(1)

    /**
     * Whether this block renders as a two-line card (line 1: declaration header, line 2: semantic summary).
     */
    val isTwoLineCard: Boolean
        get() = !header.isNullOrBlank() && kind in TWO_LINE_KINDS

    companion object {
        private val TWO_LINE_KINDS = setOf(
            SemanticBlockKind.FUNCTION,
            SemanticBlockKind.IMPL,
            SemanticBlockKind.TYPE,
        )
    }
}
