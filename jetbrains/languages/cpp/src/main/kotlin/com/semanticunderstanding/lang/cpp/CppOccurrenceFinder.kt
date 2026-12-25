package com.semanticunderstanding.lang.cpp

import com.semanticunderstanding.core.blocks.SemanticBlockKind

/**
 * Finds the occurrences of a name for "Fade Unrelated Code" without resolving it: within the enclosing function for
 * parameters, local variables, and labels, and in the whole file for everything else.
 */
internal object CppOccurrenceFinder {

    private val memberAccess = setOf(".", "->", "::")

    /** Returns the offset ranges of all occurrences of the name at [offset], or an empty list if there is none. */
    fun find(text: String, structure: CppStructure, offset: Int): List<IntRange> {
        val tokens = structure.stream.tokens
        val directive = structure.stream.directives.firstOrNull { offset in it.start..it.end }
        val candidates = if (directive != null) CppLexer.tokenizeDirective(text, directive) else tokens
        val selected = nameAt(candidates, offset) ?: return emptyList()
        val name = selected.text

        if (directive == null && !isQualified(tokens, indexAt(tokens, selected.start))) {
            val function = enclosingFunction(structure, selected.start)
            if (function != null && function.symbolName != name) {
                val body = indexAt(tokens, function.startOffset)..indexAt(tokens, function.endOffset - 1)
                if (name in CppLocalNames(tokens, body).names) {
                    return body.filter { tokens[it].text == name && !isQualified(tokens, it) }.map { rangeOf(tokens[it]) }
                }
            }
        }
        val macroTokens = structure.stream.directives.flatMap { CppLexer.tokenizeDirective(text, it) }
        return (tokens + macroTokens).filter { it.text == name }.map(::rangeOf).sortedBy { it.first }
    }

    /** The identifier that contains [offset] or, for a caret behind a word, ends at it. */
    private fun nameAt(tokens: List<CppToken>, offset: Int): CppToken? {
        val index = indexAt(tokens, offset)
        return listOf(index, index - 1)
            .mapNotNull(tokens::getOrNull)
            .firstOrNull { offset in it.start..it.end && it.type == CppTokenType.IDENTIFIER }
            ?.takeIf { it.text !in CPP_KEYWORDS }
    }

    /** Index of the last token starting at or before [offset], or -1. */
    private fun indexAt(tokens: List<CppToken>, offset: Int): Int {
        val found = tokens.binarySearchBy(offset) { it.start }
        return if (found >= 0) found else -found - 2
    }

    private fun rangeOf(token: CppToken): IntRange = token.start until token.end

    /** Whether the name at [index] is looked up in an object, class, or namespace: `config.size`, `Config::size`. */
    private fun isQualified(tokens: List<CppToken>, index: Int): Boolean =
        tokens.getOrNull(index - 1)?.text in memberAccess

    private fun enclosingFunction(structure: CppStructure, offset: Int): CppConstruct? =
        structure.constructs.lastOrNull {
            it.kind == SemanticBlockKind.FUNCTION && it.startOffset <= offset && offset < it.endOffset
        }
}

/**
 * Collects the names declared inside the function spanning the token indices [range]: parameters (also of lambdas and
 * `catch`), variables, structured bindings, initialized lambda captures, local types, and labels.
 */
private class CppLocalNames(private val tokens: List<CppToken>, private val range: IntRange) {

    val names = HashSet<String>()

    init {
        var isInBody = false
        for (index in range) {
            when (text(index)) {
                "{", ";", "}" -> {
                    isInBody = isInBody || text(index) == "{"
                    statement(index + 1)
                }
                "(" -> when {
                    text(index - 1) in STATEMENTS_WITH_DECLARATION -> statement(index + 1)
                    !isInBody || text(index - 1) == "catch" || text(index - 1) == "]" -> parameters(index + 1)
                }
                "[" -> captures(index + 1)
                "goto" -> add(index + 1)
                "class", "struct", "union", "enum" -> if (text(index + 2) == "{" || text(index + 2) == ":") add(index + 1)
                "using" -> if (text(index + 2) == "=") add(index + 1)
            }
        }
    }

    private fun text(index: Int): String = if (index in range) tokens[index].text else ""

    private fun isName(index: Int): Boolean =
        index in range && tokens[index].type == CppTokenType.IDENTIFIER && tokens[index].text !in CPP_KEYWORDS

    private fun add(index: Int) {
        if (isName(index)) names.add(tokens[index].text)
    }

    /** Handles `int width = 0, height = 0;`, `auto [key, value] = entry;`, and `label:` at [start]. */
    private fun statement(start: Int) {
        if (text(start + 1) == ":") add(start)
        var declarator = declaredName(start)
        while (declarator in range) {
            if (text(declarator) == "[") {
                for (index in declarator until skip(declarator)) add(index)
            } else {
                add(declarator)
            }
            var end = skip(declarator)
            while (end in range && text(end) !in DECLARATOR_TERMINATORS) end = skip(end)
            if (text(end) != ",") return
            declarator = end + 1
            while (text(declarator) in POINTER_OPERATORS) declarator++
            if (!isName(declarator)) return
        }
    }

    private fun parameters(start: Int) {
        var index = start
        while (index in range && text(index) != ")") {
            add(declaredName(index))
            while (index in range && text(index) != "," && text(index) != ")") {
                index = if (text(index) == "<") closeAngle(index) + 1 else skip(index)
            }
            if (text(index) == ",") index++
        }
    }

    /** Handles `[count = 0, &cache = cache_]`. */
    private fun captures(start: Int) {
        var index = start
        while (index in range && text(index) != "]") {
            if (text(index) == "&") index++
            if (text(index + 1) == "=") add(index)
            while (index in range && text(index) != "," && text(index) != "]") index = skip(index)
            if (text(index) == ",") index++
        }
    }

    /**
     * Index of the name declared by the type and declarator at [start], of the `[` of a structured binding, or -1 if
     * the tokens are no declaration.
     */
    private fun declaredName(start: Int): Int {
        var index = start
        while (text(index) == "[" && text(index + 1) == "[") index = skip(index)
        while (text(index) in DECLARATION_SPECIFIERS) index++
        val type = index
        while (text(index) in BUILT_IN_TYPES) index++
        val isAuto = index > type && text(index - 1) == "auto"
        if (index == type) {
            if (text(index) == "::") index++
            while (isName(index)) {
                index++
                if (text(index) == "<") index = closeAngle(index) + 1
                if (text(index) != "::") break
                index++
            }
            if (index == type) return -1
            if (text(index) == "auto") index++
        }
        while (text(index) in POINTER_OPERATORS) index++
        return when {
            text(index) == "[" && isAuto -> index
            text(index) == "(" && text(index + 1) == "*" && isName(index + 2) -> index + 2
            isName(index) && text(index + 1) in DECLARATOR_FOLLOWERS -> index
            else -> -1
        }
    }

    /** Index of the `>` for the `<` at [open], or [open] itself if it is a comparison. */
    private fun closeAngle(open: Int): Int {
        var level = 0
        var index = open
        while (index in range) {
            when (text(index)) {
                "<" -> level++
                ">" -> if (--level == 0) return index
                ";", "{", "}", ")" -> return open
            }
            index = if (text(index) == "(") skip(index) else index + 1
        }
        return open
    }

    /** Index after the token or bracket group at [index]. */
    private fun skip(index: Int): Int {
        var level = 0
        var position = index
        do {
            when (text(position++)) {
                "(", "[", "{" -> level++
                ")", "]", "}" -> level--
            }
        } while (level > 0 && position in range)
        return position
    }

    private companion object {
        val STATEMENTS_WITH_DECLARATION = setOf("for", "if", "while", "switch")
        val DECLARATOR_FOLLOWERS = setOf("=", ";", ",", ")", "{", "(", "[", ":")
        val DECLARATOR_TERMINATORS = setOf(",", ";", ")", "]", "}")
        val POINTER_OPERATORS = setOf("*", "&", "&&", "const", "volatile", "...")
        val DECLARATION_SPECIFIERS = setOf(
            "const", "constexpr", "constinit", "static", "volatile", "register", "thread_local", "extern", "typename",
            "struct", "class", "union", "enum",
        )
        val BUILT_IN_TYPES = setOf(
            "auto", "bool", "char", "char8_t", "char16_t", "char32_t", "double", "float", "int", "long", "short",
            "signed", "unsigned", "void", "wchar_t",
        )
    }
}
