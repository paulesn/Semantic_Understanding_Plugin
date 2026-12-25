package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.ToolDirectives

/** What a line is to the scope a block is in. */
private enum class LineRole {
    /** Blank line, between statements or inside of one. */
    BLANK,

    /** First line of something standing directly in the scope: a statement, member, element, attribute, or comment. */
    START,

    /** Rest of what started above: its body, a wrapped line, or an `else` or `catch` clause with the comments above it. */
    CONTINUED,

    /** Not in the scope, such as the line opening it, or something that structures the scope, like a label. */
    BOUNDARY,
}

/**
 * The lines around [block], which can be any range of whole lines, as seen from the scope it is in.
 *
 * Works on brackets, indentation, and a few keywords, so that it behaves the same in all languages and also while the code
 * does not parse. When in doubt, lines are attributed to the statement above them: moving a block across too much is
 * better than moving it into the middle of something.
 *
 * @property parent The innermost block around [block].
 */
internal class ScopeLines(
    source: MovableSource,
    private val block: IntRange,
    private val parent: SemanticBlock? = source.blockAround(block),
) {
    private val code = source.code
    private val siblings = source.blocks
        .map { it.startLine..it.endLine }
        .filter { (parent == null || parent.contains(it)) && !(it.first <= block.first && block.last <= it.last) }
    private val depth = code.depthOf(block.first)

    /** Number of `#if` groups around the scope. */
    private val groups = code.groupsAround(block.first)
    private val indent = code.indentOf(findIndentingLine())

    /** Last line of the constants if the block is in an enum with other members as well. */
    private val endOfConstants: Int? =
        code.bracketAround(block.first)?.let { ScopeKinds.endOfConstants(code, it) }

    /** What the scope consists of. */
    val kind: ScopeKind = ScopeKinds.scopeKindAt(code, declaringLines(block).first())

    /** Description of the parent if it is located inside of it, such as a docstring or the comments below a marker. */
    private val parentDescription: IntRange? = parent?.let { it.docLineRange ?: findStepDescription(it.startLine) }

    /** Lines of the block, including annotations above it that belong to a statement of which the block is the main part. */
    val movedLines: IntRange = attachedStart()..block.last

    /** Line of the block that is indented like its scope, unlike preprocessor directives. */
    val alignedLine: Int get() = alignedLineOf(movedLines)

    /** Whether the items of the scope are separated by commas. */
    val hasSeparators: Boolean
        get() = kind == ScopeKind.LIST || (kind == ScopeKind.CASES && code.languageId == "rust")

    /** Whether a statement, member, or element begins with the block, so that another one can be put in front of it. */
    val isStart: Boolean
        get() {
            val start = movedLines.first
            val isOtherBranch = code.isConditional(start) && !code.opensGroup(start)
            if (!code.startsInCode(start) || code.isSpliced(start) || isOtherBranch) return false
            val first = code.firstCodeLine(movedLines) ?: return true
            return !code.isInterpolation(first) && code.lowestDepthOf(first) >= depth && !continuesStatement(first)
        }

    /** Whether the block can be cut out without tearing a statement, literal, or bracket pair apart. */
    val isSeparable: Boolean
        get() {
            val next = code.nextCodeLine(block.last + 1)
            val isEnd = code.endsInCode(block.last) &&
                !code.isSpliced(block.last + 1) &&
                (next == null || roleOf(next) != LineRole.CONTINUED)
            // A step can begin inside of the block and end below it, or the other way round
            val isOverlapped = siblings.any { (it.first in movedLines) != (it.last in movedLines) }
            return isStart && isEnd && !isOverlapped && code.isBalanced(movedLines)
        }

    /**
     * Whether the block is only a part of a statement or declaration, such as an accessor of a Kotlin property or the body
     * of an `if` without braces.
     */
    val isPart: Boolean
        get() {
            if (code.isIndentationBased || kind in LISTS || kind == ScopeKind.MARKUP) return false
            val around = ScopeKinds.lineAround(code, alignedLine)
            if (around == null || isLabel(around)) return false
            // Where statements end with a character, what follows a complete one is just indented untidily
            return code.languageId == "kotlin" || !isBelowStatement(alignedLine)
        }

    /** Whether the block can stand between other statements than those of its scope. */
    val canLeave: Boolean get() = kind !in LISTS && !isPart

    /** Whether the scope of the block, which begins above [insertLine], ends there. */
    fun endsAt(insertLine: Int): Boolean {
        if (insertLine <= movedLines.last || !canReach(insertLine)) return false
        val next = code.nextCodeLine(insertLine)
        return (next == null || roleOf(next) == LineRole.BOUNDARY) &&
            (movedLines.last + 1 until insertLine).none { roleOf(it) == LineRole.BOUNDARY }
    }

    /** Whether the scope would be empty without the block although the language does not allow that. */
    val isOnlyStatement: Boolean
        get() {
            val above = code.lastCodeLine(movedLines.first - 1)
            val below = code.nextCodeLine(block.last + 1)
            val isFirst = above != null && code.codeOf(above).endsWith(":") && code.indentOf(above) < indent
            val isLast = below == null || code.indentOf(below) < indent
            return code.isIndentationBased && isFirst && isLast
        }

    /** First line of the comments and attributes attached to what starts on [line]. */
    fun lineBefore(line: Int): Int {
        var first = line
        var next = line
        var isDetached = false
        while (true) {
            val last = (next - 1 downTo -1).first { roleOf(it) != LineRole.BLANK }
            val above = statementStart(last) ?: return first
            if (!introduces(above..last)) return first
            // Other than annotations, a comment above a blank line is not about what follows
            isDetached = code.isComment(above) && (isDetached || last < next - 1)
            next = above
            if (!isDetached) first = above
        }
    }

    /** The line following everything that belongs to the statement reaching to or starting on [line]. */
    fun lineAfter(line: Int): Int {
        var next = line + 1
        var below = next
        while (true) {
            when (roleOf(below)) {
                LineRole.CONTINUED -> next = below + 1
                LineRole.BLANK -> Unit
                else -> return next
            }
            below++
        }
    }

    /** Whether [other] is in the same scope. Moving the block there may take it into or out of a `@step`, for example. */
    fun isShared(other: ScopeLines): Boolean {
        val (upper, lower) =
            if (other.movedLines.first < movedLines.first) other.movedLines to movedLines else movedLines to other.movedLines
        val leavesScope = (upper.last + 1 until lower.first).any { line ->
            val isOtherBranch =
                code.isConditional(line) && !code.opensGroup(line) && code.groupsAround(line) == groups
            val isStatement = !code.hasNoCode(line) &&
                !code.isDirective(line) &&
                code.startsInCode(line) &&
                code.depthOf(line) == depth
            isOtherBranch || code.groupsAround(line) < groups || (isStatement && code.indentOf(line) < indent)
        }
        // The statements of a branch may be aligned with its label
        val isSameKind = (kind == ScopeKind.CASES) == (other.kind == ScopeKind.CASES)
        return isSameKind && isAligned(other.movedLines) && isInSection(other.movedLines.first) && !leavesScope
    }

    /** Whether the block can become part of a scope of the given [kind] when it is moved before [insertLine]. */
    fun suits(kind: ScopeKind, insertLine: Int): Boolean {
        if (this.kind == ScopeKind.LIST && kind == ScopeKind.LIST) return fitsList(insertLine)
        val isSameClass = code.bracketAround(movedLines.first) === code.bracketAround(insertLine)
        if (isSameClass && this.kind == ScopeKind.MEMBERS && kind == ScopeKind.MEMBERS) return true
        val isExchangeable = declaringLines(movedLines)
            .filterIndexed { index, line -> index == 0 || !continuesStatement(line) }
            .all { ScopeKinds.canChangeScope(code.languageId, code.headOf(it), this.kind, kind) }
        return isExchangeable && (this.kind == kind || !namesVariable())
    }

    /** Whether the block declares a variable or field together with its type in C++, as in `struct { ... } name;`. */
    private fun namesVariable(): Boolean =
        code.languageId == "cpp" &&
            !code.headOf(alignedLine).startsWith("typedef") &&
            DECLARATOR.containsMatchIn(code.codeOf(block.last).trim())

    /**
     * Whether the block is an element of an array or a property of an object, there is another one of these around
     * [insertLine], and no separator is missing.
     */
    private fun fitsList(insertLine: Int): Boolean {
        val own = code.bracketAround(movedLines.first)
        val other = code.bracketAround(insertLine)
        val isLiteral = own?.char == '[' || (own?.char == '{' && code.languageId == "tsjs")
        val isComprehension = code.lines.indices.any {
            code.bracketAround(it) === other && COMPREHENSION.containsMatchIn(code.textOf(it))
        }
        val isSeparated =
            code.lastCharacter(movedLines)?.char == ',' && code.codeBefore(insertLine).takeLast(1) in setOf("[", "{", ",")
        return own?.char == other?.char && isLiteral && !isComprehension && isSeparated
    }

    /** Whether the block, which returns or yields something, can only be moved into a function; [other] is not in one. */
    fun escapesFunction(other: ScopeLines): Boolean =
        code.isIndentationBased &&
            !other.isInFunction(other.alignedLine) &&
            movedLines.any { RETURN.containsMatchIn(code.codeOf(it)) && !isInFunction(it, movedLines.first) }

    /** Whether the block does not become the body of something above [insertLine], such as a macro without a semicolon. */
    fun canFollow(insertLine: Int): Boolean {
        val first = code.firstCodeLine(movedLines) ?: return true
        return code.languageId !in TERMINATED_LANGUAGES || !isBody(first, code.codeBefore(insertLine))
    }

    /** Whether the lines between the block and [insertLine] are complete statements, so that it can jump over them. */
    fun canReach(insertLine: Int): Boolean = code.isBalanced(
        if (insertLine <= movedLines.first) insertLine until movedLines.first else block.last + 1 until insertLine,
    )

    /** Whether nothing but the end of the scope follows below [line]. */
    fun isLast(line: Int): Boolean = (line + 1..code.lines.lastIndex)
        .firstOrNull { !code.hasNoCode(it) && !code.isDirective(it) }
        ?.let { code.textOf(it).first() in ")]};" } == true

    /** Whether the item ending with [end] takes the remaining fields of a Rust struct from another one and has to come last. */
    fun isRemainder(end: CodeCharacter): Boolean =
        code.languageId == "rust" && kind == ScopeKind.LIST &&
            code.textOf(statementStart(end.line) ?: end.line).startsWith("..")

    /** Whether the expression ending with [end] is the value of the Rust code around it, which nothing may follow. */
    fun isResult(end: CodeCharacter): Boolean {
        if (code.languageId != "rust" || kind != ScopeKind.CODE || !isLast(end.line) || end.char in ";,") return false
        val text = code.textOf(statementStart(end.line) ?: end.line)
        if (end.char != '}' || !RUST_STATEMENT.containsMatchIn(text)) return true
        if (RUST_ITEM.containsMatchIn(text)) return false
        val bracket = code.bracketAround(movedLines.first)
        return bracket?.char == '{' && returnsValue(code.headerOf(bracket))
    }

    /** Whether the statement on [line] has to be the first one in the file, function, or class. */
    fun staysFirst(line: Int): Boolean {
        val text = code.textOf(line)
        val isTopLevel = depth == 0 && code.indentOf(line) == 0
        val isHeader = isTopLevel && FILE_HEADER.containsMatchIn(text) && isInHeader(line)
        if (isHeader || INNER_ATTRIBUTE.containsMatchIn(text)) return true
        if (!code.isIndentationBased) {
            return !isTopLevel && CONSTRUCTOR_CALL.containsMatchIn(text) && code.codeBefore(line).endsWith("{")
        }
        val above = code.lastCodeLine(line - 1)
        return DOCSTRING.containsMatchIn(text) && (above == null || code.codeOf(above).endsWith(":"))
    }

    /**
     * Whether there are only imports and the like above [line]. Others can follow further below, where they can be
     * anywhere.
     */
    private fun isInHeader(line: Int): Boolean = (0 until line).none { above ->
        val isStatement = code.depthOf(above) == 0 &&
            code.lowestDepthOf(above) == 0 &&
            code.indentOf(above) == 0 &&
            code.startsInCode(above) &&
            !code.hasNoCode(above) &&
            !code.isSpliced(above)
        val text = code.textOf(above)
        val isOther =
            !code.isDirective(above) && !FILE_HEADER.containsMatchIn(text) && !DOCSTRING.containsMatchIn(text)
        isStatement && isOther
    }

    /** First line that is not an annotation of what starts on [line]. */
    fun annotatedLine(line: Int): Int {
        var annotated = line
        while (!code.isComment(annotated) && !code.isDirective(annotated) && !isLabel(annotated)) {
            val end = lineAfter(annotated)
            if (!introduces(annotated until end)) break
            annotated = code.nextCodeLine(end) ?: break
        }
        return annotated
    }

    /** Start of the statement containing [line], or `null` outside of the scope. */
    fun statementStart(line: Int): Int? {
        val start = (line downTo -1).first { roleOf(it) != LineRole.CONTINUED && roleOf(it) != LineRole.BLANK }
        return start.takeIf { roleOf(it) == LineRole.START }
    }

    /** Whether the code above [line] ends with a statement, in a language where a character marks that. */
    fun isBelowStatement(line: Int): Boolean {
        val above = code.codeBefore(line)
        return above.takeLast(1) in STATEMENT_ENDS || (code.languageId == "cpp" && MACRO_CALL.matches(above))
    }

    /** Whether [line] is part of the statement above it. */
    fun isContinued(line: Int): Boolean = roleOf(line) == LineRole.CONTINUED

    /** Whether [line] has to stay where it is in relation to the start of its scope. */
    fun isFixed(line: Int): Boolean =
        parentDescription?.contains(line) == true ||
            // "//!" documents what contains it in Rust, and "#!" has to be the first line of a script
            (code.languageId != "cpp" && code.commentBody(line)?.startsWith("!") == true) ||
            (code.isIndentationBased && line <= 1 && ENCODING.containsMatchIn(code.commentBody(line).orEmpty()))

    /** Whether [line] only structures the code, like a marker or label, and moving code across it changes its meaning. */
    fun isFence(line: Int): Boolean {
        val comment = code.commentBody(line)
        if (comment != null) return SemanticBlockParser.isMarker(comment.trim())
        // The semicolon behind the constants of an enum may be on a line of its own
        return code.textOf(line) == ";" || (isLabel(line) && !introduces(line..line))
    }

    /** Whether the closest function or class in Python around [line], not looking above the line [from], is a function. */
    private fun isInFunction(line: Int, from: Int = 0): Boolean =
        generateSequence(ScopeKinds.lineAround(code, line)) { ScopeKinds.lineAround(code, it) }
            .takeWhile { it >= from }
            .map(code::textOf)
            .firstOrNull(PYTHON_SCOPE::containsMatchIn)
            ?.startsWith("class") == false

    /** Whether [line] marks a place between statements. */
    fun isLabel(line: Int): Boolean =
        !code.isIndentationBased && kind != ScopeKind.LIST && LABEL.containsMatchIn(code.codeOf(line).trim())

    /**
     * First line of the block or, if there are annotations, comments about it that are not its description, or
     * suppressions of warnings right above it, of what precedes these.
     */
    private fun attachedStart(): Int {
        val first = lineBefore(block.first)
        val isAttached = (first until block.first).any { line ->
            val text = code.textOf(line)
            if (code.isComment(line)) {
                DOC_COMMENT.containsMatchIn(text) || NEXT_LINE_DIRECTIVE.containsMatchIn(text)
            } else {
                roleOf(line) == LineRole.START
            }
        }
        return if (isAttached) first else remarkStart(first)
    }

    /**
     * First line of the comments from [first] on that explain the code the block begins with. If the block begins with its
     * description instead, only rulers above that belong to it.
     */
    private fun remarkStart(first: Int): Int {
        val hasDescription = code.isComment(block.first)
        if (hasDescription && DOC_COMMENT.containsMatchIn(code.textOf(block.first))) return block.first
        var start = if (hasDescription) block.first else null
        var next = block.first
        while (next > first) {
            val above = statementStart(next - 1) ?: first
            val text = (above until next).joinToString("\n", transform = code::textOf).replace(COMMENT_START, "")
            val isRuler = text.none(Char::isLetterOrDigit)
            val isFallThrough = kind == ScopeKind.CASES && FALL_THROUGH.containsMatchIn(text)
            val isAboutOthers = ToolDirectives.matches(text) || LEGAL_NOTICE.containsMatchIn(text) || isFallThrough
            if (isAboutOthers || (hasDescription && !isRuler)) break
            if (!isRuler || start != null) start = above
            next = above
        }
        return start ?: block.first
    }

    /** A line that is indented like the scope: one of the block or, if it consists of directives only, the one below it. */
    private fun findIndentingLine(): Int {
        val aligned = alignedLineOf(block)
        if (!code.isDirective(aligned)) return aligned
        return (block.last + 1..code.lines.lastIndex)
            .firstOrNull { !code.hasNoCode(it) && !code.isDirective(it) }
            ?.takeIf { code.depthOf(it) == depth && code.lowestDepthOf(it) == depth }
            ?: aligned
    }

    /** Lines of [range] on which statements, members, or elements begin, not counting the annotations above these. */
    private fun declaringLines(range: IntRange): List<Int> = range
        .filter { line ->
            val isOutside =
                code.depthOf(line) == depth && code.lowestDepthOf(line) == depth && code.indentOf(line) == indent
            isOutside && !code.hasNoCode(line) && !code.isDirective(line) && !annotates(code.codeOf(line).trim())
        }
        .ifEmpty { listOf(alignedLineOf(range)) }

    /** Whether something begins with [range] that stands in the same brackets and at the same indentation as the block. */
    private fun isAligned(range: IntRange): Boolean =
        code.bracketAround(range.first) === code.bracketAround(movedLines.first) &&
            code.groupsAround(range.first) == groups &&
            code.indentOf(alignedLineOf(range)) == indent &&
            !continuesStatement(code.firstCodeLine(range) ?: range.first)

    private fun roleOf(line: Int): LineRole {
        val isInParent = parent == null || line in parent.startLine..parent.endLine
        if (line !in code.lines.indices || !isInParent || !isInSection(line)) return LineRole.BOUNDARY
        if (code.startsInCode(line) && code.isBlank(line)) return LineRole.BLANK
        if (!code.startsInCode(line) || code.isInterpolation(line) || code.isSpliced(line)) return LineRole.CONTINUED
        val groupsAround = code.groupsAround(line)
        if (groupsAround != groups) return if (groupsAround < groups) LineRole.BOUNDARY else LineRole.CONTINUED

        val isOtherBranch = code.isConditional(line) && !code.opensGroup(line)
        val lineIndent = code.indentOf(line)
        val isDirective = code.isDirective(line)
        // Below a blank line, a comment is not the rest of one behind the code above, however it is indented
        val isOnItsOwn = code.isComment(line) && code.isBlank(line - 1) && !code.isIndentationBased
        val isNested = lineIndent > indent && !isDirective && !isOnItsOwn && !isUntidy(line)
        return when {
            isOtherBranch || code.lowestDepthOf(line) < depth -> LineRole.BOUNDARY
            code.depthOf(line) > depth || isNested -> LineRole.CONTINUED
            isFixed(line) || (isFence(line) && siblings.none { line in it }) -> LineRole.BOUNDARY
            isDirective || code.isComment(line) -> roleOfSeparator(line)
            lineIndent < indent && !isIndentedAtWill -> LineRole.BOUNDARY
            continuesStatement(line) -> LineRole.CONTINUED
            else -> LineRole.START
        }
    }

    /** Whether [line] and the block are on the same side of the semicolon in an enum with other members than constants. */
    private fun isInSection(line: Int): Boolean =
        endOfConstants == null || (line <= endOfConstants) == (block.first <= endOfConstants)

    /** The role of a comment or preprocessor directive, which depends on the code below it. */
    private fun roleOfSeparator(line: Int): LineRole {
        val next = (line + 1..code.lines.lastIndex).firstOrNull { !code.hasNoCode(it) && !code.isDirective(it) }
        val nextIndent = next?.let(code::indentOf) ?: 0
        // In other languages, comments can be indented at will, unless they are about something below a scope without brackets
        val isNextInBrackets = next != null && code.lowestDepthOf(next) == depth
        val canEndAbove = code.isIndentationBased || (isNextInBrackets && !isIndentedAtWill)
        if (canEndAbove && nextIndent < indent) {
            return if (code.indentOf(line) < indent) LineRole.BOUNDARY else LineRole.START
        }
        if (next == null || code.lowestDepthOf(next) < depth) return LineRole.START
        val isInside =
            code.depthOf(next) > depth || (nextIndent > indent && !code.isDirective(line) && !isUntidy(next))
        val isContinued = isInside || (nextIndent >= indent && continuesStatement(next))
        return if (isContinued) LineRole.CONTINUED else LineRole.START
    }

    /** Whether the scope consists of members, which are never nested without brackets, except for accessors in Kotlin. */
    private val isIndentedAtWill: Boolean
        get() = kind == ScopeKind.MEMBERS && code.languageId != "kotlin"

    /**
     * Whether [line] begins a statement or member although it is indented more than the scope, because the one above is
     * complete.
     */
    private fun isUntidy(line: Int): Boolean {
        if (code.hasNoCode(line) || continuesStatement(line)) return false
        if (code.languageId == "kotlin") {
            return (kind == ScopeKind.MEMBERS || kind == ScopeKind.FILE) &&
                ScopeKinds.isKotlinDeclaration(code.headOf(line))
        }
        val isTerminated =
            code.languageId in TERMINATED_LANGUAGES && (kind == ScopeKind.FILE || kind == ScopeKind.CODE)
        return (isIndentedAtWill || isTerminated) &&
            code.codeBefore(line).takeLast(1) in STATEMENT_ENDS &&
            !REST_OF_STATEMENT.containsMatchIn(code.textOf(line))
    }

    /** Whether [line], which is in the scope, cannot be separated from the code above it. */
    private fun continuesStatement(line: Int): Boolean {
        if (code.isComment(line) || code.isDirective(line)) {
            return code.isConditional(line) && roleOfSeparator(line) == LineRole.CONTINUED
        }
        val text = code.textOf(line)
        val isScript = code.languageId == "tsjs"
        // Promises have methods named like clauses
        val isClause = CLAUSE.containsMatchIn(code.codeOf(line).trim()) && !(isScript && (kind == ScopeKind.MEMBERS || kind == ScopeKind.LIST))
        val isWrapped = CodeLines.HEADER_CLAUSE.containsMatchIn(text) || (isScript && TAG_END.containsMatchIn(text))
        if (isClause || code.endsLoop(line) || isWrapped) return true

        val isInExpression = code.isIndentationBased && kind == ScopeKind.LIST
        val isGenerator = isScript && kind == ScopeKind.MEMBERS && text.startsWith("*")
        val isOperator = (CodeLines.LEADING_OPERATOR.containsMatchIn(text) && !isGenerator) ||
            (isInExpression && PYTHON_OPERATOR.containsMatchIn(text))
        if (isOperator && code.codeBefore(line).takeLast(1) !in OPERAND_STARTS) return true

        val above = code.codeAbove(line)
        if (isLambdaStart(line, above)) return false
        if (above.endsWith(",")) return !hasSeparators && !code.isIndentationBased
        val isTerminated = code.languageId in TERMINATED_LANGUAGES
        val isBodyOnItsOwn =
            isBody(line, if (isTerminated) code.codeBefore(line) else above) && !(isScript && above.endsWith(">"))
        val isConstructor =
            CodeLines.KOTLIN_CONSTRUCTOR.containsMatchIn(text) && KOTLIN_CLASS_HEADER.containsMatchIn(above)
        val isDeclaration =
            code.languageId == "kotlin" && (isConstructor || ScopeKinds.KOTLIN_MODIFIERS.matches(above))
        val isUnterminated = isTerminated &&
            UNTERMINATED.containsMatchIn(above) &&
            !isAnnotated(line)
        val isCalled = isScript && CALL_START.containsMatchIn(text) && CALLEE.containsMatchIn(code.codeBefore(line))
        val isPart = isBodyOnItsOwn || isDeclaration || isUnterminated || isCalled
        return isPart || CodeLines.UNFINISHED.containsMatchIn(above)
    }

    /** Whether [line] begins with the body of the statement that ends with [header] so far. */
    private fun isBody(line: Int, header: String): Boolean =
        code.textOf(line).startsWith("{") && !code.isIndentationBased && !BODY_START.containsMatchIn(header)

    /** Whether the line above [line] consists of annotations and is no part of something else. */
    private fun isAnnotated(line: Int): Boolean {
        val above = code.previousCodeLine(line) ?: return false
        return isAnnotation(code.codeOf(above).trim()) && !continuesStatement(above)
    }

    /** Whether [line] is the first one of a Kotlin lambda, whose parameters are on the line above. */
    private fun isLambdaStart(line: Int, above: String): Boolean {
        val bracket = code.bracketAround(line)
        return code.languageId == "kotlin" && above.endsWith("->") &&
            bracket?.char == '{' && bracket.line == code.previousCodeLine(line)
    }

    /** Whether [range] consists of comments, attributes, labels, or overloads that belong to the code below them. */
    private fun introduces(range: IntRange): Boolean {
        val start = range.first
        if (code.isComment(start)) return !isFence(start)
        if (code.isDirective(start)) return NEXT_STATEMENT_PRAGMA.containsMatchIn(code.textOf(start))
        if (isLabel(start)) {
            val next = code.nextCodeLine(range.last + 1)
            if (next == null || start != range.last) return false
            val expected = if (kind == ScopeKind.CASES) ScopeKinds.CASE_LABEL else LABELLED_STATEMENT
            return expected.containsMatchIn(code.textOf(next))
        }
        val text = range.joinToString("\n", transform = code::codeOf).trim()
        return annotates(text) || isOverload(text, range.last + 1)
    }

    /** Whether [text] does nothing but annotate the declaration below it. A decorator can be any expression. */
    private fun annotates(text: String): Boolean =
        if (code.isIndentationBased) DECORATOR.containsMatchIn(text) else isAnnotation(text)

    /** Whether [signature] is one of the function declared from [nextLine] on, which has to follow directly. */
    private fun isOverload(signature: String, nextLine: Int): Boolean {
        if (code.languageId != "tsjs" || !signature.endsWith(";")) return false
        val (keyword, name) = FUNCTION_NAME.find(signature)?.destructured ?: return false
        val next = code.nextCodeLine(nextLine)?.let(code::textOf).orEmpty()
        val nextName = FUNCTION_NAME.find(next)?.groupValues?.get(2)
        return (keyword.isNotEmpty() || kind == ScopeKind.MEMBERS) && name == nextName
    }

    private fun alignedLineOf(range: IntRange): Int {
        val aligned = range.filter { line ->
            val isInside = code.depthOf(line) > code.depthOf(range.first) || !code.startsInCode(line)
            !isInside && !code.isBlank(line) && !code.isDirective(line)
        }
        // Comments can be indented at will
        return aligned.firstOrNull { !code.hasNoCode(it) } ?: aligned.firstOrNull() ?: range.first
    }

    /** Comments continuing the marker on [markerLine], if there is one. */
    private fun findStepDescription(markerLine: Int): IntRange? {
        val marker = code.commentBody(markerLine)?.trim() ?: return null
        if (!SemanticBlockParser.isMarker(marker)) return null
        val end = (markerLine + 1..code.lines.size).first { line ->
            val comment = code.commentBody(line)
            comment == null || comment.startsWith("/") || comment.startsWith("!") ||
                (SemanticBlockParser.isMarker(comment.trim()) && !SemanticBlockParser.opensDescription(comment.trim()))
        }
        return markerLine until end
    }

    private companion object {
        val LISTS = setOf(ScopeKind.LIST, ScopeKind.CASES)

        /** Languages in which a line without `;`, `,`, or a bracket at its end is not a complete statement or member. */
        val TERMINATED_LANGUAGES = setOf("cpp", "java", "rust")
        val UNTERMINATED = Regex("""[\w*&>"]$|__attribute__[ \t]*\(.*\)$""")
        val STATEMENT_ENDS = setOf(";", "{", "}")

        /** What can follow a closing brace without beginning a statement. */
        val REST_OF_STATEMENT = Regex("""^(?:[{(;,)\]}]|as\b)""")

        /** Ends of a line behind which an operator is one with a single operand, or no line at all. */
        val OPERAND_STARTS = setOf(",", ";", "(", "[", "{")

        /** What a brace on a line of its own can follow without being the body of a statement. */
        val BODY_START = Regex("""(?:^|[;}{(\[:])$""")

        /** Call or tagged template on a line of its own, which JavaScript joins with the line above. */
        val CALL_START = Regex("""^[(\[`]""")
        val CALLEE = Regex("""[\w$)\]"]$""")

        /** Clause of the statement above it, but not an `else ->` branch of a Kotlin `when`. */
        val CLAUSE = Regex("""^(?:else\b(?![ \t]*->)|elif\b|except\b|catch\b|finally\b)""")

        /** Loop of a Python comprehension. */
        val COMPREHENSION = Regex("""^(?:async[ \t]+)?for\b""")

        /** Beginning of a function or class in Python. */
        val PYTHON_SCOPE = Regex("""^(?:(?:async[ \t]+)?def|class)\b""")

        /** Python statement that only functions can contain. */
        val RETURN = Regex("""^[ \t]*(?:return|yield)\b|[=(][ \t]*yield\b""")

        /** Continues an expression between brackets, such as a comprehension. */
        val PYTHON_OPERATOR = Regex("""^(?:for|async[ \t]+for|if|else|and|or|in|is|not[ \t]+in)\b""")

        /** End of a JSX tag. */
        val TAG_END = Regex("""^(?:</|/?>)""")

        /** Declarations that have to come before all others in their file. */
        val FILE_HEADER = Regex(
            """^(?:package|import|from)[ \t]+[^( \t]|^@file:|^#[ \t]*(?:include|pragma[ \t]+once)\b|^#!(?!\[)|^['"]use """,
        )

        /** Attribute of the Rust file or block containing it. */
        val INNER_ATTRIBUTE = Regex("""^#!\[""")

        /** Call of another constructor, which has to be the first statement. */
        val CONSTRUCTOR_CALL = Regex("""^(?:super|this)[ \t]*\(""")

        /** Python string that documents the module, class, or function it is the first statement of. */
        val DOCSTRING = Regex("""^[rRuU]?["']{3}""")

        /** Declaration of the encoding of a Python file, which is only recognized on its first two lines. */
        val ENCODING = Regex("""coding[:=]""")

        /** Documentation of the next declaration, but not a ruler. */
        val DOC_COMMENT = Regex("""^(?:/\*[*!](?!\*)|//[/!](?!/))""")

        /** Comment that only concerns the next line or statement. */
        val NEXT_LINE_DIRECTIVE = Regex(
            """-next(?:-line)?\b|\bNOLINTNEXTLINE\b|@ts-(?:ignore|expect-error)\b|(?:prettier|biome)-ignore\b(?!-)|""" +
                """\bnoinspection\b|\b(?:istanbul|c8|v8)[ \t]+ignore[ \t]+(?:next|if|else)\b|""" +
                """\bcppcheck-suppress\b(?!-)|\blanguage=""",
        )

        /** Delimiter a comment begins with, and what decorates its first line. */
        val COMMENT_START = Regex("""^(?:/[/*]|#)[/*!#\s]*""")

        /** Notice about the whole file, whatever is below it. */
        val LEGAL_NOTICE =
            Regex("""\bSPDX-License-Identifier|\bCopyright[ \t]+(?:\(c\)|©|\d{4})""", RegexOption.IGNORE_CASE)

        /** Remark at the end of a branch, which looks like a comment about the next one. */
        val FALL_THROUGH = Regex("""\bfall(?:s|ing)?[ \t-]?thr(?:ough|u)\b""", RegexOption.IGNORE_CASE)

        /** Preprocessor directive that only concerns the next statement. */
        val NEXT_STATEMENT_PRAGMA = Regex(
            """^#[ \t]*pragma[ \t]+(?:omp|acc|unroll|nounroll|ivdep|GCC[ \t]+(?:unroll|ivdep)|clang[ \t]+loop)\b""",
        )

        /**
         * Place in a sequence of statements, such as `case 1:`, `public:`, or the target of a jump, which is `name@` in
         * Kotlin.
         */
        val LABEL = Regex(
            """^(?:(?:case|default)\b.*|(?:(?:public|protected|private)[ \t]+)?[A-Za-z_]\w*[ \t]*):$|^[A-Za-z_]\w*@$""",
        )

        /** Statements that `break` and `continue` can refer to by a label above them. */
        val LABELLED_STATEMENT = Regex("""^(?:for|while|do|switch|if)\b|^\{""")

        /** Expressions and items that are complete statements in Rust without a semicolon if they end with a brace. */
        val RUST_STATEMENT = Regex(
            """^(?:if|match|loop|while|for|unsafe|const|pub|fn|struct|enum|union|trait|impl|mod|extern|static|async[ \t]+(?:unsafe[ \t]+)?fn)\b|^'\w+:|^\{|^[\w:]+!""",
        )

        /** Beginning of a Rust item, which has no value. */
        val RUST_ITEM = Regex(
            """^(?:pub\b|(?:(?:const|async|unsafe|extern(?:[ \t]*"\w*")?)[ \t]+)*""" +
                """(?:fn|struct|enum|union|trait|impl|mod|static)\b|extern\b|macro_rules!)""",
        )

        /** Declaration of a TypeScript function or method up to its parameters. */
        val FUNCTION_NAME = Regex(
            """^(?:(?:export|default|declare|async|public|protected|private|static|abstract|override)\s+)*(function\s+)?([\w$]+)\s*[(<]""",
        )

        /** Name of a variable behind the body of its type, but not an attribute like `__packed`. */
        val DECLARATOR = Regex("""^\}\s*[*&]*\s*(?!__)\w+\s*[;,\[=]""")

        /** Macro on a line of its own, such as one beginning a namespace. */
        val MACRO_CALL = Regex("""\s*[A-Z_][A-Z0-9_]*(?:\(.*\))?""")

        /** Header of a Kotlin class that may go on with its constructor. */
        val KOTLIN_CLASS_HEADER = Regex("""(?<![.\w:])class \w[^={}]*$""")

        /** Annotation, attribute, or template header up to its arguments. */
        val ANNOTATION_NAME = Regex(
            """^(?:@[\w.:]+|(?:__attribute__|__declspec|alignas)(?=[ \t]*\()|#(?=\[)|(?=\[\[)|template(?=[ \t]*<)|""" +
                """requires(?:[ \t]+requires)?(?:[ \t]*\([^()]*\))?(?=[ \t]*[({]))[ \t]*""",
        )

        val DECORATOR = Regex("""^@\w""")

        fun SemanticBlock.contains(range: IntRange): Boolean = startLine <= range.first && range.last <= endLine

        /** Whether [code] consists of annotations, attributes, or template headers without the declaration they belong to. */
        fun isAnnotation(code: String): Boolean {
            var rest = code
            while (rest.isNotEmpty()) {
                val name = ANNOTATION_NAME.find(rest)?.value?.length ?: return false
                val end = name + argumentsLength(rest.drop(name))
                if (end == 0) return false
                rest = rest.drop(end).trimStart()
            }
            return code.isNotEmpty()
        }

        /** Length of the arguments [text] begins with, which may end on another line, or 0 if it does not begin with a bracket. */
        fun argumentsLength(text: String): Int {
            val (open, close) = if (text.startsWith("<")) "<" to ">" else "([{" to ")]}"
            var depth = 0
            for ((index, char) in text.withIndex()) {
                if (char in open) depth++ else if (char in close) depth--
                if (depth == 0) return if (index == 0) 0 else index + 1
            }
            return text.length
        }

        /** Header of a Rust block whose value is assigned to something. */
        val ASSIGNED_BLOCK = Regex("""(?:^|[^=!<>])= ?(?:unsafe)?$""")

        /** Whether the Rust function, closure, or block with [header] has a return type, or its value is assigned. */
        fun returnsValue(header: String): Boolean {
            if (ASSIGNED_BLOCK.containsMatchIn(header)) return true
            val signature = header.removePrefix("(").removePrefix("[").substringBefore(" where ")
            var depth = 0
            for ((index, char) in signature.withIndex()) {
                val isArrow = signature.startsWith("->", index)
                if (isArrow && depth == 0) return true
                if (char in "(<[") depth++
                if (char in ")]" || (char == '>' && signature.getOrNull(index - 1) != '-')) depth--
            }
            return false
        }
    }
}
