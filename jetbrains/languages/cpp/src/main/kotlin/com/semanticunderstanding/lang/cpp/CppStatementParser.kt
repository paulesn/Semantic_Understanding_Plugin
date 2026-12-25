package com.semanticunderstanding.lang.cpp

import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.exits.ExitPointKind
import com.semanticunderstanding.core.lang.SemanticBlockFactory.compactLabel
import com.semanticunderstanding.core.lang.SemanticBlockFactory.ellipsized

/** Collects what the parsers of a file's token fragments find; unordered. */
internal class CppParseResult {
    val constructs = ArrayList<CppConstruct>()
    val functions = ArrayList<CppFunction>()
    val exits = ArrayList<ExitPoint>()
}

/** What kind of declarations or statements a brace pair encloses. */
internal enum class CppScope { NAMESPACE, CLASS, FUNCTION }

/** Statement a `break` leaves. */
internal enum class CppBreakTarget { UNKNOWN, LOOP, SWITCH }

/** Syntactic surroundings of a statement. */
internal data class CppContext(
    val scope: CppScope,
    val breakTarget: CppBreakTarget = CppBreakTarget.UNKNOWN,
    val path: List<CppScopeName> = emptyList(),
) {
    fun nested(scope: CppScope, names: List<CppScopeName> = emptyList()) = CppContext(scope, path = path + names)

    fun breaking(target: CppBreakTarget) = copy(breakTarget = target)
}

/**
 * Tolerant recursive-descent parser for the statements and declarations in [tokens].
 *
 * It classifies code by its shape instead of resolving names, so macros, unknown types, and incomplete code are fine.
 * Positions are token indices; a function named after a construct takes the index of its first token and returns the
 * index after its last one. A `{` without a counterpart encloses the rest of the tokens, and constructs containing one
 * are not reported.
 */
internal class CppStatementParser(
    tokens: List<CppToken>,
    private val result: CppParseResult,
) : CppDeclarationReader(tokens) {

    private class ScopeRange(val start: Int, val end: Int, val context: CppContext)

    /** Everything in front of a declaration's own first token. */
    private class Prefix(val start: Int, val next: Int, val templates: List<String>, val attributes: List<IntRange>)

    private val scopes = ArrayList<ScopeRange>()
    private val exceptionSpecifications = HashSet<Int>()
    private var depth = 0

    /** Parses [tokens] as a complete file. */
    fun parseFile() {
        parseFragment(CppContext(CppScope.NAMESPACE))
    }

    /** Parses [tokens] as an excerpt found in [context]. */
    fun parseFragment(context: CppContext) {
        statements(0, tokens.size, context)
        CppExitPointFinder(tokens, match, ::contextAt, exceptionSpecifications, result.exits).find()
    }

    /** Context of the innermost brace pair around [offset]. */
    fun contextAt(offset: Int): CppContext =
        scopes.lastOrNull { offset in it.start until it.end }?.context ?: CppContext(CppScope.NAMESPACE)

    /** Text of the condition between [open] and [close], clipped for a label. */
    private fun condition(open: Int, close: Int): String = compactLabel(source(open + 1, close), CONDITION_LENGTH)

    /** Splits `[[nodiscard, deprecated("x")]]` groups into single attributes. */
    private fun attributeTexts(groups: List<IntRange>): List<String> = groups
        .flatMap { group -> splitByComma(group.first + 2, group.last - 1).map { source(it.first, it.last + 1) } }
        .filter { it.isNotEmpty() }
        .distinct()

    private fun report(
        kind: SemanticBlockKind,
        label: String,
        first: Int,
        last: Int,
        isDeclaration: Boolean = false,
        header: String? = null,
        symbolName: String? = null,
        attributes: List<IntRange> = emptyList(),
        details: List<String> = emptyList(),
        body: Int? = null,
        isCaseGroup: Boolean = false,
        function: CppFunction? = null,
    ) {
        // The construct is not finished yet.
        if (last >= tokens.size) return
        result.constructs.add(
            CppConstruct(
                kind = kind,
                label = label,
                startOffset = tokens[first].start,
                endOffset = tokens[last].end,
                startLine = tokens[first].line,
                endLine = tokens[last].endLine,
                isDeclaration = isDeclaration,
                header = header,
                symbolName = symbolName,
                attributes = attributeTexts(attributes),
                details = details,
                bodyLine = body?.let { tokens[it].line },
                isCaseGroup = isCaseGroup,
                function = function,
            ),
        )
    }

    // region Statements

    /** Runs [parse] for the inside of a brace pair, i.e. the tokens [from] until [to], unless they are nested too deep. */
    private inline fun scope(from: Int, to: Int, context: CppContext, parse: () -> Unit) {
        if (depth >= MAX_DEPTH || from >= tokens.size) return
        depth++
        scopes.add(ScopeRange(tokens[from].start, if (to < tokens.size) tokens[to].start else Int.MAX_VALUE, context))
        parse()
        depth--
    }

    private fun statements(from: Int, to: Int, context: CppContext) = scope(from, to, context) {
        var index = from
        while (index < to) index = statement(index, to, context)
    }

    /** Parses the inside of the braces at [open] and returns the index after them. */
    private fun body(open: Int, context: CppContext): Int {
        statements(open + 1, match[open], context)
        return match[open] + 1
    }

    /** Parses one statement or declaration and returns an index greater than [index]. */
    private fun statement(index: Int, to: Int, context: CppContext): Int =
        maxOf(statementOrDeclaration(index, to, context), index + 1)

    private fun statementOrDeclaration(index: Int, to: Int, context: CppContext): Int {
        when (text(index)) {
            "{" -> return bareBlock(index, context)
            ";", "}", ")", "]" -> return index + 1
            "if" -> if (isIf(index)) return ifChain(index, to, context)
            "else" -> return nestedStatement(index + 1, to, context)
            "for" -> if (text(index + 1) == "(" || text(index + 1) == "co_await") return forLoop(index, to, context)
            "while" -> if (text(index + 1) == "(") return whileLoop(index, to, context)
            "do" -> return doLoop(index, to, context)
            "switch" -> if (text(index + 1) == "(") return switchStatement(index, to, context)
            "try" -> if (text(index + 1) == "{") return tryStatement(index, context)
            "catch" -> if (text(index + 1) == "(") return catchClause(index, context)
            "case", "default" -> if (isCaseLabel(index)) return caseColon(index, to) + 1
            "break" -> if (text(index + 1) == ";") {
                if (context.breakTarget != CppBreakTarget.SWITCH) {
                    result.exits.add(ExitPoint(tokens[index].line, tokens[index].start, ExitPointKind.BREAK, "break"))
                }
                return index + 2
            }
            "namespace" -> return namespace(index, index, to, context)
            "export" -> when (text(index + 1)) {
                "{" -> return body(index + 1, context)
                "namespace", "inline", "template" -> return index + 1
            }
            "inline" -> if (text(index + 1) == "namespace") return namespace(index, index + 1, to, context)
            "return", "co_return", "co_yield", "throw", "goto", "continue", "delete" ->
                return expression(index + 1, to, context)
            "public", "private", "protected" -> accessLabelEnd(index)?.let { return it }
        }
        if (isName(index) && text(index + 1) == ":") return index + 2
        return declaration(index, to, context)
    }

    /** Parses the statement controlled by an `if` or a loop. Its braces belong to the controlling statement. */
    private fun nestedStatement(index: Int, to: Int, context: CppContext): Int = when {
        index >= to -> index
        text(index) == "{" -> body(index, context)
        depth >= MAX_DEPTH -> index + 1
        else -> {
            depth++
            statement(index, to, context).also { depth-- }
        }
    }

    /**
     * Skips an expression up to and including its `;`, looking for the statements nested in it. Also ends in front of
     * a statement keyword, since the `;` must be missing then.
     */
    private fun expression(from: Int, to: Int, context: CppContext): Int {
        var index = from
        while (index < to) {
            val symbol = text(index)
            if (symbol == ";") return index + 1
            if (symbol in STATEMENT_KEYWORDS && isIdentifier(index)) return index
            index = operand(index, context)
        }
        return to
    }

    /** Looks for lambdas and statement blocks in the tokens [from] until [to]. */
    private fun nestedCode(from: Int, to: Int, context: CppContext) {
        var index = from
        while (index < to) index = operand(index, context)
    }

    /** Skips one token or bracket group, looking for lambdas and statement blocks inside. */
    private fun operand(index: Int, context: CppContext): Int {
        if (text(index) == "[" && isLambda(index)) return lambda(index, context)
        if (text(index) != "(" && text(index) != "[" && text(index) != "{" || match[index] == NONE) return index + 1
        if (depth >= MAX_DEPTH) return match[index] + 1
        depth++
        // An unclosed brace is more likely the start of a body than that of an initializer.
        if (match[index] == tokens.size || isStatementArgument(index)) {
            statements(index + 1, match[index], context.copy(scope = CppScope.FUNCTION))
        } else {
            nestedCode(index + 1, minOf(match[index], tokens.size), context)
        }
        depth--
        return match[index] + 1
    }

    /** Whether the braces at [index] are statements passed to a macro, or a GNU statement expression `({ ... })`. */
    private fun isStatementArgument(index: Int): Boolean {
        if (text(index) != "{" || text(index - 1) != "(" && text(index - 1) != ",") return false
        var inside = index + 1
        while (inside < match[index]) {
            if (text(inside) == ";") return true
            inside = skip(inside)
        }
        return false
    }

    /** Whether the `if` at [index] starts a statement, i.e. it is not a stray word in malformed code. */
    private fun isIf(index: Int): Boolean {
        val condition = conditionStart(index)
        return text(condition) == "(" || text(condition) == "{" && condition > index + 1
    }

    private fun ifChain(start: Int, to: Int, context: CppContext): Int {
        val attributes = ArrayList<IntRange>()
        val open = conditionStart(start)
        val head = source(start, open)
        val label = if (text(open) == "(" && match[open] != NONE) "$head (${condition(open, match[open])})" else head

        var next = ifBranch(start, to, context, attributes)
        while (next < to && text(next) == "else") {
            if (text(next + 1) == "if" && isIf(next + 1)) {
                next = ifBranch(next + 1, to, context, null)
            } else {
                next = nestedStatement(next + 1, to, context)
                break
            }
        }
        report(SemanticBlockKind.CONTROL_FLOW, label, start, next - 1, attributes = attributes)
        return next
    }

    private fun ifBranch(start: Int, to: Int, context: CppContext, attributes: MutableList<IntRange>?): Int {
        var index = conditionStart(start)
        if (text(index) == "(") index = operand(index, context)
        return nestedStatement(skipAttributes(index, attributes), to, context)
    }

    /** Index after the `if`, `if constexpr`, `if !consteval`, or `if CONSTEXPR_MACRO` at [start]. */
    private fun conditionStart(start: Int): Int = when {
        text(start + 1) == "constexpr" || text(start + 1) == "consteval" || isMacroName(text(start + 1)) -> start + 2
        text(start + 1) == "!" && text(start + 2) == "consteval" -> start + 3
        else -> start + 1
    }

    private fun forLoop(start: Int, to: Int, context: CppContext): Int {
        val open = if (text(start + 1) == "(") start + 1 else start + 2
        if (text(open) != "(" || match[open] == NONE) return open
        val head = if (open == start + 1) "for" else "for co_await"
        return loop(start, open, "$head (${condition(open, match[open])})", to, context)
    }

    private fun whileLoop(start: Int, to: Int, context: CppContext): Int {
        val open = start + 1
        if (match[open] == NONE) return open + 1
        return loop(start, open, "while (${condition(open, match[open])})", to, context)
    }

    private fun loop(start: Int, open: Int, label: String, to: Int, context: CppContext): Int {
        val attributes = ArrayList<IntRange>()
        val bodyStart = skipAttributes(operand(open, context), attributes)
        val next = nestedStatement(bodyStart, to, context.breaking(CppBreakTarget.LOOP))
        report(SemanticBlockKind.LOOP, label, start, next - 1, attributes = attributes)
        return next
    }

    private fun doLoop(start: Int, to: Int, context: CppContext): Int {
        var next = nestedStatement(start + 1, to, context.breaking(CppBreakTarget.LOOP))
        var label = "do"
        if (text(next) == "while" && text(next + 1) == "(" && match[next + 1] != NONE) {
            label = "do ... while (${condition(next + 1, match[next + 1])})"
            next = operand(next + 1, context)
            if (text(next) == ";") next++
        }
        report(SemanticBlockKind.LOOP, label, start, next - 1)
        return next
    }

    private fun switchStatement(start: Int, to: Int, context: CppContext): Int {
        val open = start + 1
        if (match[open] == NONE) return open + 1
        val inside = context.breaking(CppBreakTarget.SWITCH)
        val attributes = ArrayList<IntRange>()
        val block = skipAttributes(operand(open, context), attributes)
        val next = if (text(block) == "{") {
            caseGroups(block + 1, minOf(match[block], tokens.size), inside)
            match[block] + 1
        } else {
            nestedStatement(block, to, inside)
        }
        val label = "switch (${condition(open, match[open])})"
        report(SemanticBlockKind.CONTROL_FLOW, label, start, next - 1, attributes = attributes)
        return next
    }

    /** Parses the body of a `switch`: successive labels and the statements up to the next label form one group. */
    private fun caseGroups(from: Int, to: Int, context: CppContext) = scope(from, to, context) {
        var index = from
        while (index < to) {
            if (!isCaseLabel(index)) {
                index = statement(index, to, context)
                continue
            }
            val start = index
            val labels = ArrayList<String>()
            while (index < to && isCaseLabel(index)) {
                val colon = caseColon(index, to)
                labels.add(if (text(index) == "default") "default" else source(index + 1, colon))
                index = colon + 1
            }
            val firstStatement = index
            while (index < to && !isCaseLabel(index)) {
                // Braces around the whole group are part of it, not a scope of their own.
                index = if (index == firstStatement && text(index) == "{") {
                    body(index, context)
                } else {
                    statement(index, to, context)
                }
            }
            val values = compactLabel(labels.joinToString(), CONDITION_LENGTH)
            report(
                kind = SemanticBlockKind.CONTROL_FLOW,
                label = if (labels.first() == "default") "$values: ..." else "case $values: ...",
                first = start,
                last = index - 1,
                isCaseGroup = true,
            )
        }
    }

    private fun isCaseLabel(index: Int): Boolean = when (text(index)) {
        "case" -> caseColon(index, tokens.size) != NONE
        "default" -> text(index + 1) == ":"
        else -> false
    }

    private fun caseColon(start: Int, to: Int): Int {
        var index = start + 1
        var conditionals = 0
        while (index < to) {
            when (text(index)) {
                "?" -> conditionals++
                ":" -> if (conditionals-- == 0) return index
                ";", "{", "}", ")", "]" -> return NONE
            }
            index = skip(index)
        }
        return NONE
    }

    private fun tryStatement(start: Int, context: CppContext): Int {
        val handlers = start + 1
        var next = body(handlers, context)
        val caught = ArrayList<String>()
        while (next < tokens.size && text(next) == "catch" && text(next + 1) == "(") {
            caughtType(next + 1)?.let(caught::add)
            next = catchClause(next, context)
        }
        report(
            kind = SemanticBlockKind.ERROR,
            label = if (caught.isEmpty()) "try" else "try / catch",
            first = start,
            last = next - 1,
            details = catchDetails(caught),
        )
        return next
    }

    private fun catchDetails(types: List<String>): List<String> =
        if (types.isEmpty()) emptyList() else listOf("Catches: ${types.distinct().joinToString(" | ")}")

    private fun catchClause(start: Int, context: CppContext): Int {
        val open = start + 1
        if (match[open] == NONE) return open + 1
        val block = match[open] + 1
        if (text(block) != "{") return block
        val next = body(block, context)
        report(
            kind = SemanticBlockKind.ERROR,
            label = "catch (${condition(open, match[open])})",
            first = start,
            last = next - 1,
            body = block,
        )
        return next
    }

    private fun bareBlock(start: Int, context: CppContext): Int {
        if (context.scope == CppScope.FUNCTION) {
            val guards = guards(start + 1, minOf(match[start], tokens.size))
            if (guards.isEmpty()) {
                report(SemanticBlockKind.CONTROL_FLOW, "scope", start, match[start])
            } else {
                report(
                    kind = SemanticBlockKind.RESOURCE,
                    label = "scope: ${compactLabel(guards.first().first, CONDITION_LENGTH)}",
                    first = start,
                    last = match[start],
                    details = listOf("Manages: ${guards.joinToString("; ") { it.second }}"),
                )
            }
        }
        return body(start, context)
    }

    // endregion

    // region Declarations

    private fun namespace(start: Int, keyword: Int, to: Int, context: CppContext): Int {
        var index = skipAttributes(keyword + 1)
        val names = ArrayList<String>()
        val nameStart = index
        while (isName(index)) {
            names.add(text(index++))
            if (text(index) != "::") break
            index++
            if (text(index) == "inline") index++
        }
        val nameEnd = index
        while (index < to && text(index) !in NAMESPACE_TERMINATORS) index = skip(index)
        if (text(index) != "{") return expression(index, to, context)

        val name = source(nameStart, nameEnd)
        report(
            kind = SemanticBlockKind.TYPE,
            label = "namespace ${name.ifEmpty { "(anonymous)" }}",
            first = start,
            last = match[index],
            isDeclaration = true,
            header = source(start, index),
            symbolName = name.ifEmpty { null },
        )
        val path = names.ifEmpty { listOf("") }.map { CppScopeName(it, isNamespace = true) }
        return body(index, context.nested(CppScope.NAMESPACE, path))
    }

    /** End of `public:` or `private slots:` at [index], or `null` if it is something else. */
    private fun accessLabelEnd(index: Int): Int? = when {
        text(index + 1) == ":" -> index + 2
        isName(index + 1) && text(index + 2) == ":" -> index + 3
        else -> null
    }

    private fun prefix(start: Int, to: Int): Prefix {
        val templates = ArrayList<String>()
        val attributes = ArrayList<IntRange>()
        var index = start
        while (index < to) {
            val angle = if (text(index) == "template" && text(index + 1) == "<") closeAngle(index + 1) else NONE
            if (angle != NONE) {
                val parameters = index + 1
                index = angle + 1
                if (text(index) == "requires") index = constraint(index + 1)
                templates.add(source(parameters, index))
            } else if (isAttribute(index)) {
                index = skipAttributes(index, attributes)
            } else {
                break
            }
        }
        return Prefix(start, index, templates, attributes)
    }

    private fun templateDetails(prefix: Prefix): List<String> {
        val parameters = prefix.templates.filter { it != "<>" }
        if (parameters.isEmpty()) return emptyList()
        return listOf("Template: ${ellipsized(parameters.joinToString(" "), TEMPLATE_LENGTH)}")
    }

    private fun declaration(start: Int, to: Int, context: CppContext): Int {
        val prefix = prefix(start, to)
        val first = prefix.next
        if (first >= to) return to
        if (first > start && (text(first) in STATEMENT_KEYWORDS || text(first) == "{")) {
            return statement(first, to, context)
        }
        when (text(first)) {
            "concept", "using" -> aliasEnd(prefix, to, context)?.let { return it }
            "extern" -> if (text(first + 2) == "{" && tokens[first + 1].type == CppTokenType.STRING) {
                val label = source(first, first + 2)
                report(SemanticBlockKind.TYPE, label, start, match[first + 2], header = label)
                return body(first + 2, context)
            }
        }
        macroStatementEnd(first, to, context)?.let {
            nestedCode(first, it, context)
            return it
        }
        return declarators(prefix, to, context)
    }

    /** Parses `concept Name = ...;` and `using Name = ...;`. */
    private fun aliasEnd(prefix: Prefix, to: Int, context: CppContext): Int? {
        val name = prefix.next + 1
        val attributes = prefix.attributes.toMutableList()
        val equals = skipAttributes(name + 1, attributes)
        if (!isName(name) || text(equals) != "=") return null
        val next = expression(equals + 1, to, context)
        if (text(next - 1) != ";") return next
        val header = source(prefix.next, name + 1)
        report(
            kind = SemanticBlockKind.TYPE,
            label = header,
            first = prefix.start,
            last = next - 1,
            isDeclaration = true,
            header = header,
            symbolName = text(name),
            attributes = attributes,
            details = templateDetails(prefix),
        )
        return next
    }

    /**
     * End of a macro invocation at [first] that is a statement of its own despite lacking a `;`, e.g. `Q_OBJECT` or
     * `DISALLOW_COPY(Foo)`: an upper-case name with nothing else on its line. Without arguments it could also be a
     * return type or an export macro of the next line, which outside classes is assumed unless a line is left blank.
     */
    private fun macroStatementEnd(first: Int, to: Int, context: CppContext): Int? {
        if (!isName(first) || !isMacroName(text(first))) return null
        val hasArguments = text(first + 1) == "(" && match[first + 1] != NONE
        val next = if (hasArguments) match[first + 1] + 1 else first + 1
        if (next >= to || !isIdentifier(next) && text(next) != "~" && !isAttribute(next)) return null
        if (text(next) in SIGNATURE_KEYWORDS) return null
        val distance = tokens[next].line - tokens[next - 1].endLine
        val minDistance = if (hasArguments || context.scope == CppScope.CLASS) 1 else 2
        return if (distance >= minDistance) next else null
    }

    /**
     * Parses a declaration or expression statement. The first `name(...)` is taken for a function's name and parameter
     * list until something contradicts it; what follows decides whether a `{` opens a body or an initializer.
     */
    private fun declarators(prefix: Prefix, to: Int, context: CppContext): Int {
        val first = prefix.next
        val attributes = prefix.attributes.toMutableList()
        val angles = HashMap<Int, Int>()
        var operator: Pair<IntRange, String>? = null
        var function: Declarator? = null
        var signatureEnd = NONE
        var isSignature = true
        var hasTrailingType = false

        fun define(body: Int, headerEnd: Int): Int = functionDefinition(
            prefix, attributes, checkNotNull(function), body, if (signatureEnd != NONE) signatureEnd else headerEnd,
            isTryBlock = signatureEnd != NONE, context,
        )

        fun isDefinition(): Boolean =
            function != null && isSignature && (context.scope != CppScope.FUNCTION || hasReturnType(first, function!!))

        var index = first
        while (index < to) {
            val symbol = text(index)
            when (symbol) {
                ";" -> {
                    if (isSignature) function?.let { declareFunction(prefix, it, index, context) }
                    return index + 1
                }
                "=" -> {
                    if (function != null && isSignature && text(index + 2) == ";" && text(index + 1) in PURE_SPECIFIERS) {
                        declareFunction(prefix, function, index + 2, context)
                        return index + 3
                    }
                    return expression(index + 1, to, context)
                }
                "(" -> {
                    val close = match[index]
                    if (close != NONE && isSignature) {
                        val candidate = declarator(first, index, angles, operator)
                            ?: if (function == null) functionReturningPointer(index) else null
                        val isBetter = function == null || isMacroName(function.name) && function.qualifiers.isEmpty()
                        if (candidate != null && isBetter && (function == null || !isMacroName(candidate.name))) {
                            function = candidate
                        }
                    }
                    index = operand(index, context)
                    continue
                }
                "[" -> {
                    if (isAttribute(index)) {
                        index = skipAttributes(index, attributes)
                    } else {
                        isSignature = isSignature && function == null
                        index = operand(index, context)
                    }
                    continue
                }
                "<" -> {
                    val angle = if (index > first && isIdentifier(index - 1)) closeAngle(index) else NONE
                    if (angle != NONE) {
                        angles[angle] = index
                        index = angle + 1
                        continue
                    }
                    isSignature = isSignature && function == null
                }
                "{" -> {
                    if (isDefinition()) return define(index, headerEnd = index)
                    macroBlock(first, function.takeIf { isSignature }, index, to, context)?.let { return it }
                    index = operand(index, context)
                    continue
                }
                ":" -> if (isDefinition()) {
                    val body = constructorBody(index + 1, to)
                    if (body != NONE) {
                        nestedCode(index + 1, body, context)
                        return define(body, headerEnd = index)
                    }
                }
                "->" -> hasTrailingType = true
                "try" -> if (function != null) signatureEnd = index
                "throw" -> if (function != null && text(index + 1) == "(") exceptionSpecifications.add(index)
                "requires" -> if (function != null) {
                    index = maxOf(constraint(index + 1), index + 1)
                    continue
                }
                "operator" -> {
                    val end = operatorEnd(index, to)
                    val isWord = isIdentifier(index + 1)
                    operator = index..<end to "operator${if (isWord) " " else ""}${source(index + 1, end)}"
                    index = end
                    continue
                }
                "class", "struct", "union", "enum" -> if (function == null) {
                    typeDefinition(prefix, attributes, index, to, context)?.let { return it }
                }
            }
            if (index > first && startsNewStatement(index, function != null && !hasTrailingType, context)) {
                val previousLine = tokens[index - 1].endLine
                // `EXPORT(x) void run() {`: what looked like a function is a macro in front of the real declaration.
                if (symbol !in DECLARATION_KEYWORDS || tokens[index].line > previousLine) return index
                function = null
            }
            if (function != null && !isIdentifier(index) && symbol !in SIGNATURE_PUNCTUATORS) isSignature = false
            index++
        }
        return to
    }

    /** Whether the token at [index] cannot continue a declaration, so that a `;` must be missing in front of it. */
    private fun startsNewStatement(index: Int, isAfterParameters: Boolean, context: CppContext): Boolean {
        val word = text(index)
        val previous = text(index - 1)
        return when {
            !isIdentifier(index) || previous == "::" || previous == "." || previous == "->" -> false
            word == "try" -> context.scope == CppScope.FUNCTION
            word in STATEMENT_KEYWORDS -> true
            word == "namespace" -> previous != "using"
            word == "template" -> text(index + 1) == "<"
            word == "public" || word == "private" || word == "protected" ->
                context.scope == CppScope.CLASS && accessLabelEnd(index) != null
            else -> isAfterParameters && word in DECLARATION_KEYWORDS
        }
    }

    private fun functionDefinition(
        prefix: Prefix,
        attributes: List<IntRange>,
        function: Declarator,
        body: Int,
        headerEnd: Int,
        isTryBlock: Boolean,
        context: CppContext,
    ): Int {
        val inside = context.nested(CppScope.FUNCTION)
        var next = body(body, inside)
        val caught = ArrayList<String>()
        while (isTryBlock && next < tokens.size && text(next) == "catch" && text(next + 1) == "(") {
            caughtType(next + 1)?.let(caught::add)
            next = catchClause(next, inside)
        }

        // `TEST(Suite, Name) { ... }` and the like: the macro's arguments are what identifies the function.
        val isMacro = context.scope == CppScope.NAMESPACE && function.nameStart == prefix.next &&
            function.qualifiers.isEmpty() && isMacroName(function.name)
        report(
            kind = SemanticBlockKind.FUNCTION,
            label = if (isMacro) {
                "${function.name}(${condition(function.open, function.close)})"
            } else {
                "${source(function.nameStart, function.unqualifiedStart)}${function.name}(...)"
            },
            first = prefix.start,
            last = next - 1,
            isDeclaration = true,
            header = sourceWithout(prefix.next, headerEnd, attributes),
            symbolName = if (isMacro) macroSymbol(function) else function.name,
            attributes = attributes,
            details = templateDetails(prefix) + catchDetails(caught),
            function = declareFunction(prefix, function, next - 1, context),
        )
        return next
    }

    /** Records [function] for header lookups; [last] is the index of its last token. */
    private fun declareFunction(prefix: Prefix, function: Declarator, last: Int, context: CppContext): CppFunction? {
        if (context.scope == CppScope.FUNCTION || last >= tokens.size) return null
        val isFree = context.scope == CppScope.NAMESPACE && function.qualifiers.isEmpty()
        return CppFunction(
            path = context.path + function.qualifiers.map { CppScopeName(it, isNamespace = false) },
            name = function.name,
            parameterTypes = parameterTypes(function),
            hasInternalLinkage = isFree && (prefix.next until function.nameStart).any { text(it) == "static" },
            startLine = tokens[prefix.start].line,
            endLine = tokens[last].endLine,
        ).also(result.functions::add)
    }

    /**
     * Parses `NAME(...) { ... }` and `NAME { ... }` where a statement is expected: a loop such as `Q_FOREACH`, or
     * another macro taking a block such as `SECTION("...")`. Returns `null` if the braces are an initializer.
     */
    private fun macroBlock(first: Int, function: Declarator?, open: Int, to: Int, context: CppContext): Int? {
        val hasArguments = function != null && function.nameStart == first && function.close == open - 1
        val hasName = isName(first) && open == first + 1 && !continuesExpression(match[open] + 1, to)
        if (!hasArguments && !hasName) return null
        if (context.scope != CppScope.FUNCTION) return body(open, context)

        val name = text(first)
        val isLoop = loopMacroRegex.containsMatchIn(name)
        val inside = if (isLoop) context.breaking(CppBreakTarget.LOOP) else context
        var next = body(open, inside)
        while (next < to && text(next) == "else") next = nestedStatement(next + 1, to, inside)
        report(
            kind = if (isLoop) SemanticBlockKind.LOOP else SemanticBlockKind.CONTROL_FLOW,
            label = if (hasArguments) "$name(${condition(first + 1, open - 1)})" else name,
            first = first,
            last = next - 1,
        )
        return next
    }

    private fun continuesExpression(index: Int, to: Int): Boolean =
        index < to && !isIdentifier(index) && text(index) != "{" && text(index) != "~"

    /** Parses the class, struct, union, or enum whose keyword is at [keyword], or returns `null` if it has no body. */
    private fun typeDefinition(
        prefix: Prefix,
        attributes: MutableList<IntRange>,
        keyword: Int,
        to: Int,
        context: CppContext,
    ): Int? {
        var index = keyword + 1
        val isEnum = text(keyword) == "enum"
        if (isEnum && (text(index) == "class" || text(index) == "struct")) index++
        val kindLabel = source(keyword, index)

        val names = ArrayList<IntRange>()
        val ownAttributes = ArrayList<IntRange>()
        while (index < to && text(index) != "{") {
            when {
                isAttribute(index) -> index = skipAttributes(index, ownAttributes)
                text(index) == ":" -> {
                    while (index < to && text(index) != "{") {
                        if (text(index) == ";") return null
                        index = skipType(index)
                    }
                }
                text(index) == "(" -> {
                    // Arguments of `alignas`, `__attribute__`, or an export macro; otherwise a function's parameters.
                    if (match[index] == NONE || isName(index - 1) && !isMacroName(text(index - 1))) return null
                    if (isName(index - 1)) names.removeLastOrNull()
                    index = match[index] + 1
                }
                names.isNotEmpty() && text(index) == "final" && text(index + 1) in TYPE_NAME_FOLLOWERS -> index++
                isName(index) || text(index) == "::" -> {
                    val end = qualifiedId(index)
                    if (end == index) return null
                    names.add(index until end)
                    index = end
                }
                text(index) in TYPE_PREFIX_KEYWORDS -> index++
                else -> return null
            }
        }
        if (index >= to) return null
        // `struct stat info{};` declares a variable, whereas `class EXPORT Foo {` starts with a macro.
        val isVariable = names.size > 1 && !isMacroName(source(names[0].first, names[0].last + 1))
        if (isVariable && context.scope == CppScope.FUNCTION) return null

        val open = index
        val close = match[open]
        attributes.addAll(ownAttributes)
        val name = names.lastOrNull { !isMacroName(source(it.first, it.last + 1)) } ?: names.lastOrNull()
        // `typedef struct { ... } Point;` is known by the name after its body.
        val alias = if (name == null && isName(close + 1)) text(close + 1) else null
        val displayName = name?.let { source(it.first, it.last + 1) } ?: alias
        val components = name?.let(::components) ?: listOf(alias.orEmpty())
        report(
            kind = SemanticBlockKind.TYPE,
            label = if (displayName == null) kindLabel else "$kindLabel $displayName",
            first = prefix.start,
            last = close,
            isDeclaration = true,
            header = sourceWithout(prefix.next, open, attributes) + if (alias != null) " $alias" else "",
            symbolName = components.last().ifEmpty { null },
            attributes = attributes,
            details = templateDetails(prefix),
        )
        if (!isEnum) {
            body(open, context.nested(CppScope.CLASS, components.map { CppScopeName(it, isNamespace = false) }))
        }

        val next = close + 1
        return when {
            text(next) == ";" -> next + 1
            next < to && tokens[next].line == tokens[close].endLine -> expression(next, to, context)
            else -> next
        }
    }

    // endregion

    // region Lambdas

    private fun isLambda(open: Int): Boolean {
        val close = match[open]
        if (close == NONE || isAttribute(open) || text(close + 1) !in LAMBDA_FOLLOWERS) return false
        val previous = tokens.getOrNull(open - 1) ?: return true
        return when (previous.type) {
            CppTokenType.IDENTIFIER -> previous.text in EXPRESSION_KEYWORDS
            CppTokenType.PUNCTUATOR ->
                previous.text != ")" && previous.text != "]" && previous.text != ">" &&
                    // A structured binding: `auto&& [key, value]{entry}`.
                    !(previous.text.startsWith("&") && text(open - 2) == "auto")
            else -> false
        }
    }

    private fun lambda(start: Int, context: CppContext): Int {
        nestedCode(start + 1, match[start], context)
        var index = match[start] + 1
        if (text(index) == "<") index = skipType(index)
        while (index < tokens.size && text(index) != "{") {
            if (text(index) == "throw") exceptionSpecifications.add(index)
            when {
                text(index) == "requires" -> index = maxOf(constraint(index + 1), index + 1)
                isAttribute(index) -> index = skipAttributes(index)
                text(index) == "<" && closeAngle(index) != NONE -> index = closeAngle(index) + 1
                isIdentifier(index) || text(index) == "(" || text(index) in TYPE_PUNCTUATORS || text(index) == "->" ->
                    index = skip(index)
                else -> return match[start] + 1
            }
        }
        if (index >= tokens.size) return match[start] + 1

        val next = body(index, context.nested(CppScope.FUNCTION))
        val variable = if (text(start - 1) == "=" && isName(start - 2)) "${text(start - 2)} = " else ""
        report(
            kind = SemanticBlockKind.CLOSURE,
            label = "$variable${compactLabel(source(start, index), CONDITION_LENGTH)} { ... }",
            first = start,
            last = next - 1,
            body = index,
        )
        return next
    }

    // endregion

    companion object {
        /** Nesting beyond this is ignored; it only occurs in generated or malicious code. */
        private const val MAX_DEPTH = 200
        private const val CONDITION_LENGTH = 40
        private const val TEMPLATE_LENGTH = 160

        private val loopMacroRegex = Regex("for_?(?:each|all|ever)|^for_", RegexOption.IGNORE_CASE)

        /** Keywords that start a declaration and cannot follow a parameter list. */
        private val DECLARATION_KEYWORDS = setOf(
            "auto", "bool", "char", "class", "constexpr", "double", "enum", "explicit", "extern", "float", "friend",
            "inline", "int", "long", "short", "signed", "static", "struct", "template", "typedef", "union", "unsigned",
            "using", "virtual", "void",
        )

        /** Keywords that follow a parameter list. */
        private val SIGNATURE_KEYWORDS =
            setOf("noexcept", "const", "volatile", "override", "final", "requires", "try", "throw")
        private val PURE_SPECIFIERS = setOf("default", "delete", "0")
        private val NAMESPACE_TERMINATORS = setOf("{", "=", ";", "}")
        private val SIGNATURE_PUNCTUATORS = setOf("::", "*", "&", "&&", "||", "!", "->", "...", ">", ":", ")")
        private val TYPE_PREFIX_KEYWORDS = setOf("alignas", "__attribute__", "__declspec", "_Alignas")
        private val TYPE_NAME_FOLLOWERS = setOf("{", ":")
        private val LAMBDA_FOLLOWERS = setOf(
            "(", "{", "<", "->", "[", "mutable", "constexpr", "consteval", "static", "noexcept", "requires",
            "__attribute__",
        )
    }
}
