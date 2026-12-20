package com.semanticunderstanding.core.lang

/**
 * Determines where newly generated or user-inserted descriptions are placed relative
 * to a target block's start line.
 */
enum class CommentInsertionMode {
    /** Inserts comments immediately above the target block (Rust, C++, Java, Kotlin, TS/JS). */
    ABOVE_BLOCK,

    /** Inserts docstrings as the first indented statement inside the block body (Python). */
    INSIDE_BODY_FIRST_LINE,
}

/**
 * Describes a language's comment delimiters for parsing virtual semantic blocks
 * (`@step` / `@end`, `region` / `endregion`) and sanitizing LLM-generated descriptions.
 *
 * @property linePrefix Leading delimiter for single-line comments (e.g., `"//"`, `"#"`, `"{/*"`).
 * @property lineSuffix Optional trailing delimiter for inline block-style comments (e.g., `"*/}"` for JSX).
 * @property stripPrefixes Prefixes stripped from LLM-generated lines before re-applying a template.
 * @property docInsertionMode Where doc comments/docstrings are inserted for structural blocks.
 */
data class CommentSyntax(
    val linePrefix: String,
    val lineSuffix: String = "",
    val stripPrefixes: List<String> = listOf("///", "//!", "//", "#"),
    val docInsertionMode: CommentInsertionMode = CommentInsertionMode.ABOVE_BLOCK,
) {
    /**
     * Strips [linePrefix] and optional [lineSuffix] from a trimmed source line,
     * returning the inner comment body or `null` if [trimmedLine] is not a matching comment.
     */
    fun extractCommentBody(trimmedLine: String): String? {
        if (!trimmedLine.startsWith(linePrefix)) return null
        val afterPrefix = trimmedLine.removePrefix(linePrefix)
        if (lineSuffix.isEmpty()) return afterPrefix
        if (!afterPrefix.endsWith(lineSuffix)) return null
        return afterPrefix.removeSuffix(lineSuffix)
    }

    companion object {
        /** Standard C-style `//` comments (Rust, C++, Kotlin, Java, TypeScript/JavaScript). */
        val C_STYLE = CommentSyntax(
            linePrefix = "//",
            stripPrefixes = listOf("///", "//!", "//", "/**", "*/", "* "),
        )

        /** Hash `#` comments with inside-body docstring insertion (Python). */
        val HASH_STYLE = CommentSyntax(
            linePrefix = "#",
            stripPrefixes = listOf("#", "\"\"\"", "'''"),
            docInsertionMode = CommentInsertionMode.INSIDE_BODY_FIRST_LINE,
        )

        /** JSX/TSX `{/* ... */}` comments. */
        val JSX_STYLE = CommentSyntax(
            linePrefix = "{/*",
            lineSuffix = "*/}",
            stripPrefixes = listOf("{/*", "*/}", "/**", "*/", "* ", "//"),
        )
    }
}
