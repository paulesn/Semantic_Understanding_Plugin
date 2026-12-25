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
 * @property alternates Additional syntaxes accepted when *reading* comment lines (e.g., JSX comments in TSX files).
 *   New comments are always written with the primary syntax.
 * @property singleQuotedStrings Whether `'...'` delimits strings (Python, JS/TS) rather than character literals.
 * @property multiLineStringDelimiters Delimiters of string literals that may span lines (e.g., `"""`, `` ` ``),
 *   whose contents must never be mistaken for comments.
 * @property unicodeEscapes Whether `\u0041` is translated before comments are recognized, so that a malformed one
 *   inside a comment is an error and `\u002a\u002f` ends it (Java).
 * @property nestedBlockComments Whether a block comment may contain others and ends only after all of them (Rust, Kotlin).
 */
data class CommentSyntax(
    val linePrefix: String,
    val lineSuffix: String = "",
    val stripPrefixes: List<String> = listOf("///", "//!", "//", "#"),
    val docInsertionMode: CommentInsertionMode = CommentInsertionMode.ABOVE_BLOCK,
    val alternates: List<CommentSyntax> = emptyList(),
    val singleQuotedStrings: Boolean = false,
    val multiLineStringDelimiters: List<String> = emptyList(),
    val unicodeEscapes: Boolean = false,
    val nestedBlockComments: Boolean = false,
) {
    /**
     * Strips the comment delimiters from a trimmed source line, trying the primary syntax and then
     * [alternates]. Returns the inner comment body or `null` if [trimmedLine] is not a matching comment.
     */
    fun extractCommentBody(trimmedLine: String): String? =
        extractOwnCommentBody(trimmedLine)
            ?: alternates.firstNotNullOfOrNull { it.extractOwnCommentBody(trimmedLine) }

    private fun extractOwnCommentBody(trimmedLine: String): String? {
        if (!trimmedLine.startsWith(linePrefix)) return null
        val afterPrefix = trimmedLine.removePrefix(linePrefix)
        if (lineSuffix.isEmpty()) return afterPrefix
        if (!afterPrefix.endsWith(lineSuffix)) return null
        return afterPrefix.removeSuffix(lineSuffix)
    }

    companion object {
        /** Standard C-style `//` comments (C++, and the basis of the other languages with braces). */
        val C_STYLE = CommentSyntax(
            linePrefix = "//",
            stripPrefixes = listOf("///", "//!", "//", "/**", "*/", "* "),
        )

        /** Rust, which differs from [C_STYLE] in nesting block comments. */
        val RUST_STYLE = C_STYLE.copy(nestedBlockComments = true)

        /** C-style comments for languages with `"""` raw strings (Kotlin). */
        val JVM_STYLE = C_STYLE.copy(multiLineStringDelimiters = listOf("\"\"\""), nestedBlockComments = true)

        /** Java, which translates unicode escapes everywhere, and whose block comments end at the first delimiter. */
        val JAVA_STYLE = JVM_STYLE.copy(unicodeEscapes = true, nestedBlockComments = false)

        /** Hash `#` comments with inside-body docstring insertion (Python). */
        val HASH_STYLE = CommentSyntax(
            linePrefix = "#",
            stripPrefixes = listOf("#", "\"\"\"", "'''"),
            docInsertionMode = CommentInsertionMode.INSIDE_BODY_FIRST_LINE,
            singleQuotedStrings = true,
            multiLineStringDelimiters = listOf("\"\"\"", "'''"),
        )

        /** JSX/TSX `{/* ... */}` comments. */
        val JSX_STYLE = CommentSyntax(
            linePrefix = "{/*",
            lineSuffix = "*/}",
            stripPrefixes = listOf("{/*", "*/}", "/**", "*/", "* ", "//"),
            singleQuotedStrings = true,
            multiLineStringDelimiters = listOf("`"),
        )

        /** JavaScript/TypeScript: `//` comments, also reading `{/* ... */}` markers inside JSX. */
        val JS_STYLE = C_STYLE.copy(
            alternates = listOf(JSX_STYLE),
            singleQuotedStrings = true,
            multiLineStringDelimiters = listOf("`"),
        )
    }
}
