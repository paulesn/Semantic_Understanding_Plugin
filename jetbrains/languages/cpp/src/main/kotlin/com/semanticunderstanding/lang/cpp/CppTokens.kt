package com.semanticunderstanding.lang.cpp

/** Lexical category of a [CppToken]. Keywords are identifiers; the scanner tells them apart by their text. */
internal enum class CppTokenType { IDENTIFIER, NUMBER, STRING, CHAR, PUNCTUATOR }

/**
 * A piece of C++ code outside comments and preprocessor directives.
 *
 * @property text Source text, including quotes and prefixes of literals.
 * @property start Offset of the first character.
 * @property end Offset after the last character.
 * @property line 0-based line of [start].
 * @property endLine 0-based line of the last character; differs from [line] for multi-line literals only.
 */
internal class CppToken(
    val type: CppTokenType,
    val text: String,
    val start: Int,
    val end: Int,
    val line: Int,
    val endLine: Int = line,
)

/**
 * A `// ...` or `/* ... */` comment.
 *
 * @property ownsLines Whether nothing but whitespace shares the comment's first and last line.
 */
internal class CppComment(
    val text: String,
    val start: Int,
    val line: Int,
    val endLine: Int,
    val ownsLines: Boolean,
)

/**
 * A preprocessor directive with its continuation lines.
 *
 * @property name Directive name without the `#`, e.g. `ifdef`.
 * @property argument Rest of the directive without comments, whitespace collapsed.
 * @property tokenIndex Number of code tokens located before the directive.
 */
internal class CppDirective(
    val name: String,
    val argument: String,
    val start: Int,
    val end: Int,
    val line: Int,
    val endLine: Int,
    val tokenIndex: Int,
)

/** Lexical structure of one file: code, comments, and preprocessor directives, each in source order. */
internal class CppTokenStream(
    val tokens: List<CppToken>,
    val comments: List<CppComment>,
    val directives: List<CppDirective>,
)

/** Words that cannot name a function, type, or variable. */
internal val CPP_KEYWORDS: Set<String> = setOf(
    "alignas", "alignof", "asm", "__asm", "__asm__", "auto", "bool", "break", "case", "catch", "char", "char8_t",
    "char16_t", "char32_t", "class", "co_await", "co_return", "co_yield", "concept", "const", "const_cast", "consteval",
    "constexpr", "constinit", "continue", "decltype", "default", "delete", "do", "double", "dynamic_cast", "else",
    "enum", "explicit", "export", "extern", "false", "float", "for", "friend", "goto", "if", "inline", "int", "long",
    "mutable", "namespace", "new", "noexcept", "nullptr", "operator", "private", "protected", "public", "register",
    "reinterpret_cast", "requires", "return", "short", "signed", "sizeof", "static", "static_assert", "static_cast",
    "struct", "switch", "template", "this", "thread_local", "throw", "true", "try", "typedef", "typeid", "typename",
    "typeof", "__typeof__", "union", "unsigned", "using", "virtual", "void", "volatile", "wchar_t", "while",
    "__attribute__", "__declspec", "_Alignas", "_Atomic",
)

/**
 * Joins [tokens] into a single line of source without comments: gaps become one space, except for line breaks right
 * inside brackets, after `::`, and before commas, so that wrapped declarations read as if they were written on one line.
 *
 * Stops once [maxLength] characters are reached, which keeps labels of long statements cheap.
 */
internal fun joinTokens(tokens: List<CppToken>, maxLength: Int = Int.MAX_VALUE): String {
    val result = StringBuilder()
    var openAngles = 0
    for ((index, token) in tokens.withIndex()) {
        val previous = tokens.getOrNull(index - 1)
        if (previous != null && token.start > previous.end) {
            val isWrapped = token.line > previous.endLine
            val hugsNeighbour = previous.text in HUGGING_OPENERS || token.text in HUGGING_CLOSERS ||
                openAngles > 0 && (previous.text == "<" || token.text == ">")
            if (!isWrapped || !hugsNeighbour) result.append(' ')
        }
        if (token.text == "<" && (previous == null || previous.text == "template" || previous.end == token.start)) {
            openAngles++
        } else if (token.text == ">" && openAngles > 0) {
            openAngles--
        }
        result.append(if (token.endLine > token.line) token.text.replace(WHITESPACE, " ") else token.text)
        if (result.length >= maxLength) break
    }
    return result.toString()
}

private val HUGGING_OPENERS = setOf("(", "[", "::")
private val HUGGING_CLOSERS = setOf(")", "]", ",")
private val WHITESPACE = Regex("\\s+")
