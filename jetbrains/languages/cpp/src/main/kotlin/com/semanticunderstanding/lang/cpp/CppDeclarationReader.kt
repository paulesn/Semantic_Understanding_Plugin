package com.semanticunderstanding.lang.cpp

/** Look-ahead that tells what a declaration declares, before anything is reported. */
internal open class CppDeclarationReader(tokens: List<CppToken>) : CppTokenReader(tokens) {

    /**
     * Name and parameter list of a potential function. The qualified name starts at [nameStart] and its unqualified
     * part at [unqualifiedStart]; [open] and [close] are the parentheses.
     */
    protected class Declarator(
        val nameStart: Int,
        val unqualifiedStart: Int,
        val name: String,
        val qualifiers: List<String>,
        val open: Int,
        val close: Int,
    )

    /** The potential function whose parameter list opens at [open], judging by the tokens in front of it. */
    protected fun declarator(
        first: Int,
        open: Int,
        angles: Map<Int, Int>,
        operator: Pair<IntRange, String>?,
    ): Declarator? {
        var start: Int
        val name: String
        if (operator != null) {
            start = operator.first.first
            name = operator.second
        } else {
            // `area [[nodiscard]] ()`: attributes may also follow the name.
            var nameEnd = open
            while (text(nameEnd - 1) == "]" && match[nameEnd - 1] > first && isAttribute(match[nameEnd - 1])) {
                nameEnd = match[nameEnd - 1]
            }
            start = nameBefore(nameEnd, angles)
            if (start < first) return null
            val isDestructor = start > first && text(start - 1) == "~"
            name = if (isDestructor) "~${text(start)}" else text(start)
            if (isDestructor) start--
        }
        val unqualifiedStart = start
        val qualifiers = ArrayDeque<String>()
        while (start - 1 > first && text(start - 1) == "::") {
            val qualifier = nameBefore(start - 1, angles)
            if (qualifier < first) break
            qualifiers.addFirst(text(qualifier))
            start = qualifier
        }
        if (start > first && text(start - 1) in MEMBER_ACCESS) return null
        return Declarator(start, unqualifiedStart, name, qualifiers, open, match[open])
    }

    /** Index of the name that ends in front of [end], ignoring its template arguments, or [NONE]. */
    protected fun nameBefore(end: Int, angles: Map<Int, Int>): Int {
        val name = (angles[end - 1] ?: end) - 1
        return if (isName(name)) name else NONE
    }

    /** Handles `void (*signal(int number))(int)`: the name and parameters are inside the parentheses at [open]. */
    protected fun functionReturningPointer(open: Int): Declarator? {
        if (text(open + 1) != "*" || text(match[open] + 1) != "(") return null
        var name = open + 2
        while (name < match[open] && !isName(name)) name++
        if (text(name + 1) != "(" || match[name + 1] == NONE) return null
        return Declarator(name, name, text(name), emptyList(), name + 1, match[name + 1])
    }

    /**
     * Whether a type precedes the name of [function], or it is an out-of-class constructor. Inside functions this tells
     * a definition, seen after a missing `}`, from calls and macros.
     */
    protected fun hasReturnType(first: Int, function: Declarator): Boolean {
        if (function.nameStart == first) return function.qualifiers.lastOrNull() == function.name.removePrefix("~")
        var index = first
        while (index < function.nameStart) {
            if (text(index) in EXPRESSION_KEYWORDS) return false
            if (!isIdentifier(index) && text(index) !in TYPE_PUNCTUATORS) return false
            index = skipType(index)
        }
        return true
    }

    /** Index after the operator symbol, type, or literal suffix that follows the `operator` keyword at [index]. */
    protected fun operatorEnd(index: Int, to: Int): Int {
        var end = index + 1
        if (text(end) == "(" && text(end + 1) == ")") return end + 2
        while (end < to && text(end) != "(" && text(end) != ";" && text(end) != "{") {
            val angle = if (text(end) == "<" && isIdentifier(end - 1) && end > index + 1) closeAngle(end) else NONE
            end = if (angle != NONE) angle + 1 else end + 1
        }
        return end
    }

    /** Index of the body following the member initializer list that starts at [from], or [NONE]. */
    protected fun constructorBody(from: Int, to: Int): Int {
        var index = from
        while (index < to) {
            val name = index
            while (index < to && text(index) != "(" && text(index) != "{") {
                if (text(index) == ";") return NONE
                index = skipType(index)
            }
            if (index >= to || match[index] == NONE) return NONE
            // Conditional compilation can leave a comma in front of the body.
            if (index == name) return if (text(index) == "{") index else NONE
            index = match[index] + 1
            if (text(index) == "...") index++
            if (text(index) == "{") return index
            if (text(index) == ",") index++
        }
        return NONE
    }

    /** Index after the constraint of a `requires` clause, e.g. `(A<T> || B<T>) && requires(T x) { x.y(); }`. */
    protected fun constraint(from: Int): Int {
        var index = from
        while (true) {
            while (text(index) == "!") index++
            when (text(index)) {
                "(" -> index = skip(index)
                "requires" -> {
                    index++
                    if (text(index) == "(") index = skip(index)
                    if (text(index) == "{") index = skip(index)
                }
                else -> index = qualifiedId(index)
            }
            if (text(index) != "&&" && text(index) != "||") return index
            index++
        }
    }

    protected fun parameterTypes(function: Declarator): List<String> {
        val types = splitByComma(function.open + 1, function.close).map { parameter ->
            var end = parameter.first
            while (end <= parameter.last && text(end) != "=") end = skip(end)
            end = minOf(end, parameter.last + 1)
            while (end > parameter.first && text(end - 1) == "]") end = match[end - 1].coerceAtLeast(parameter.first)
            val hasName = end - parameter.first > 1 && isName(end - 1) && text(end - 2) != "::"
            source(parameter.first, if (hasName) end - 1 else end)
        }
        return if (types == listOf("void")) emptyList() else types
    }

    protected fun macroSymbol(function: Declarator): String {
        val arguments = splitByComma(function.open + 1, function.close)
        val names = arguments.map { if (it.first == it.last && isName(it.first)) text(it.first) else null }
        val isTest = testMacroRegex.containsMatchIn(function.name)
        return (if (isTest) names.getOrNull(1) else null) ?: names.firstOrNull() ?: function.name
    }

    /** Names in a qualified name without template arguments: `[Outer, Inner]` for `Outer<T>::Inner`. */
    protected fun components(range: IntRange): List<String> {
        val names = ArrayList<String>()
        var index = range.first
        while (index <= range.last) {
            if (isName(index)) names.add(text(index))
            index = skipType(index)
        }
        return names.ifEmpty { listOf("") }
    }

    /** `std::exception` for `catch (const std::exception& e)`. */
    protected fun caughtType(open: Int): String? {
        if (match[open] == NONE) return null
        val type = (open + 1 until match[open]).filter { text(it) !in REFERENCE_QUALIFIERS }.toMutableList()
        if (type.size > 1 && isName(type.last()) && text(type[type.lastIndex - 1]) != "::") type.removeLast()
        return joinTokens(type.map(tokens::get)).ifEmpty { null }
    }

    /**
     * RAII guards declared by the first [GUARD_STATEMENTS] statements of a block, each as a call such as
     * `lock_guard(mutex_)` and as its full declaration.
     */
    protected fun guards(from: Int, to: Int): List<Pair<String, String>> {
        val found = ArrayList<Pair<String, String>>()
        var start = from
        repeat(GUARD_STATEMENTS) {
            var end = start
            while (end < to && text(end) != ";") {
                if (text(end) in STATEMENT_KEYWORDS) return found
                end = skip(end)
            }
            if (end >= to) return found
            guard(start, end)?.let { found.add(it to source(start, end)) }
            start = end + 1
        }
        return found
    }

    protected fun guard(start: Int, end: Int): String? {
        var index = skipAttributes(start)
        while (text(index) == "const" || text(index) == "static") index++
        if (text(index) == "auto") {
            index++
            while (text(index) == "&" || text(index) == "&&") index++
            if (!isName(index) || text(index + 1) != "=") return null
            index += 2
        }
        val isInitializer = text(index - 1) == "="

        var type = ""
        while (isName(index) && index < end) {
            type = text(index++)
            if (text(index) == "<") index = skipType(index)
            if (text(index) != "::") break
            index++
        }
        if (!guardTypeRegex.containsMatchIn(type)) return null
        if (!isInitializer) {
            // Without a variable name this is a call, e.g. `takeLock(mutex)`.
            if (!isName(index)) return null
            index++
        }
        val hasArguments = (text(index) == "(" || text(index) == "{") && match[index] in index + 2..end
        return if (hasArguments) "$type(${source(index + 1, match[index])})" else type
    }

    companion object {
        private const val GUARD_STATEMENTS = 3
        private val guardTypeRegex = Regex(
            "(?:Guard|Lock|Locker|Scope|_guard|_lock|_scope)$|^Scoped[A-Z]|^scope_(?:exit|fail|success)$|^gil_scoped_",
        )
        private val testMacroRegex = Regex("TEST|BENCHMARK")

        /** Keywords after which an expression, never a declared name, follows. */
        val EXPRESSION_KEYWORDS: Set<String> = setOf(
            "return", "co_return", "co_yield", "co_await", "throw", "new", "delete", "case", "else", "do", "goto", "sizeof",
        )
        val TYPE_PUNCTUATORS: Set<String> = setOf("::", "*", "&", "&&", "<", ">", "(", ",", "...")
        private val REFERENCE_QUALIFIERS = setOf("const", "volatile", "&", "&&")
    }
}
