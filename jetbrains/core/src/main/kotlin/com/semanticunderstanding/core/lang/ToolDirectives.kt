package com.semanticunderstanding.core.lang

/**
 * Recognizes comments addressed to tools (linters, type checkers, formatters, coverage) rather than to readers.
 *
 * Directives change how the adjacent code is processed, so they must stay visible next to it and never become
 * part of a description.
 */
object ToolDirectives {

    private val directiveRegex = Regex(
        listOf(
            """noqa\b""",
            """(?:flake8|ruff|pylint|mypy|pyright|isort|yapf|pragma|tslint|cspell)\s*:""",
            """type\s*:\s*ignore\b""",
            """fmt\s*:\s*(?:off|on|skip)\b""",
            """nosec\b""",
            """eslint-(?:disable|enable|env)\b""",
            """@ts-(?:ignore|expect-error|nocheck|check)\b""",
            """prettier-ignore\b""",
            """biome-ignore\b""",
            """(?:istanbul|c8|v8)\s+ignore\b""",
            """NOLINT(?:NEXTLINE|BEGIN|END)?\b""",
            """clang-format\s+(?:off|on)\b""",
            """noinspection\b""",
            """@formatter\s*:""",
            """ktlint-(?:disable|enable)\b""",
            """NOSONAR\b""",
            """NOPMD\b""",
            """CHECKSTYLE(?:\s*[:.]|\s+(?:OFF|ON|IGNORE)\b)""",
            """cppcheck-suppress""",
            """IWYU\s+pragma\b""",
            """language=""",
        ).joinToString("|", prefix = "^(?:", postfix = ")"),
        RegexOption.IGNORE_CASE,
    )

    /** Those for the code below their comment, as opposed to its own line, a range of lines, or the whole file. */
    private val codeBelowRegex = Regex(
        listOf(
            """(?:pylint|tslint|cspell)\s*:\s*disable-next(?:-line)?\b""",
            """pragma\s*:\s*(?:allow|white)list\s+nextline\b""",
            """eslint-disable-next-line\b""",
            """@ts-(?:ignore|expect-error)\b""",
            """(?:prettier|biome)-ignore(?![\w-])""",
            """(?:istanbul|c8|v8)\s+ignore\s+(?:next|if|else)\b""",
            """NOLINTNEXTLINE\b""",
            """noinspection\b""",
            """CHECKSTYLE\s+IGNORE\b.*\bFOR\s+NEXT\b""",
            """cppcheck-suppress(?![\w-])""",
            // Unlike `#language='en';`, a private field in JavaScript
            """language=[\w#+-]+(?:\s|$)""",
        ).joinToString("|", prefix = "^(?:", postfix = ")"),
        RegexOption.IGNORE_CASE,
    )

    /** A line consisting of a comment, which is in braces between JSX tags. */
    private val commentLineRegex = Regex("""(?://+|#+)(.*)|\{?/\*+(.*?)\*/}?""")

    /** Another comment opened inside a comment, as in `# explained here  # noqa: E501`. */
    private val nestedCommentRegex = Regex("""(?:^|\s)(?:#|//)\s*""")

    /**
     * Returns `true` when [commentBody] (delimiters stripped) is a tool directive or carries one in a nested
     * comment.
     */
    fun matches(commentBody: String): Boolean =
        commentBody.split(nestedCommentRegex).any { directiveRegex.containsMatchIn(it.trimStart()) }

    /**
     * Returns `true` when [line] consists of a comment with a directive for the code below it, such as
     * `// eslint-disable-next-line`. Another comment between the two would take its place.
     */
    fun isForCodeBelow(line: String): Boolean {
        val (lineComment, blockComment) = commentLineRegex.matchEntire(line.trim())?.destructured ?: return false
        val body = lineComment + blockComment
        return "*/" !in body && body.split(nestedCommentRegex).any { codeBelowRegex.containsMatchIn(it.trimStart()) }
    }
}
