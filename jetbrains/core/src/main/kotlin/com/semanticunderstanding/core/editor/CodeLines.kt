package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.editor.DescriptionPlacement.indentationOf
import com.semanticunderstanding.core.lang.CommentInsertionMode
import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.LineContext
import com.semanticunderstanding.core.lang.ScannedLine

/** A character of code and its position. */
internal data class CodeCharacter(val line: Int, val column: Int, val char: Char)

/**
 * An opening bracket.
 *
 * @property outer The bracket around this one.
 */
internal class Bracket(val line: Int, val column: Int, val char: Char, val outer: Bracket?) {

    /** Number of brackets that are open behind this one, including itself. */
    val depth: Int = (outer?.depth ?: 0) + 1
}

/**
 * What can be said about the [lines] of a file without parsing it: comments, brackets, and conditional compilation. This
 * works the same for all languages and does not depend on the code being complete.
 *
 * Together with [ScopeKinds], [ScopeLines], and [BlockMovement], it is ported 1:1 to TypeScript.
 */
internal class CodeLines(val lines: List<String>, val languageId: String, val syntax: CommentSyntax) {

    /** Whether indentation instead of braces delimits scopes. */
    val isIndentationBased = syntax.docInsertionMode == CommentInsertionMode.INSIDE_BODY_FIRST_LINE

    private val scanned: List<ScannedLine> = CommentScanner.scan(lines, syntax)
    private val texts = lines.map(String::trim)
    private val indents = lines.map(::widthOfIndentation)

    /** Whether there is nothing but comments and white space on each line. */
    private val isWithoutCode = lines.indices.map { line ->
        val isInComment = scanned[line].start == LineContext.BLOCK_COMMENT && scanned[line].code.isBlank()
        isBlank(line) || isInComment || isComment(line)
    }

    /** Lines of directives including those they are continued on with a backslash. */
    private val directives: Set<Int> = if (languageId == "cpp") findDirectives() else emptySet()

    /** Innermost bracket open before each line, and at the end of the file. */
    private val brackets = arrayOfNulls<Bracket>(lines.size + 1)

    /** Lowest number of open brackets within each line. */
    private val lowestDepths = IntArray(lines.size)

    /** Number of `#if` groups around each line, counting `#if` itself as outside and its other directives as inside. */
    private val groups = IntArray(lines.size + 1)

    init {
        findBrackets()
    }

    /** Lines with the `while` of a `do` loop that began above. */
    private val loopEnds: Set<Int> = if (languageId in DO_LOOPS) findLoopEnds() else emptySet()

    /** From the first to the last directive of the include guard, if there is one. */
    private val includeGuard: IntRange? = findIncludeGuard()

    /** Text of [line] without the white space around it. */
    fun textOf(line: Int): String = texts.getOrElse(line) { "" }

    /** Width of the white space [line] begins with. */
    fun indentOf(line: Int): Int = indents.getOrElse(line) { 0 }

    /** Column of the first character of [line] that is no white space. */
    private fun startOf(line: Int): Int = indentationOf(lines[line]).length

    /** Whether [line] begins in code instead of a string literal or comment. */
    fun startsInCode(line: Int): Boolean = scanned.getOrNull(line)?.start == LineContext.CODE

    /** Whether [line] ends in code instead of a string literal or comment. */
    fun endsInCode(line: Int): Boolean = scanned.getOrNull(line)?.end == LineContext.CODE

    /** Innermost bracket around the start of [line]. */
    fun bracketAround(line: Int): Bracket? = brackets.getOrNull(line)

    /** Number of open brackets before [line]. */
    fun depthOf(line: Int): Int = bracketAround(line)?.depth ?: 0

    /** Lowest number of open brackets within [line]. */
    fun lowestDepthOf(line: Int): Int = lowestDepths.getOrElse(line) { 0 }

    /** Number of `#if` groups around [line]. */
    fun groupsAround(line: Int): Int = groups.getOrElse(line) { 0 }

    /** Whether all brackets and `#if` groups that are opened in [range] are closed there, and no others. */
    fun isBalanced(range: IntRange): Boolean {
        val depth = depthOf(range.first)
        val groups = groupsAround(range.first)
        val leavesScope = range.any { line ->
            lowestDepthOf(line) < depth || (groupsAround(line) <= groups && isConditional(line) && !opensGroup(line))
        }
        return !leavesScope && depthOf(range.last + 1) == depth && groupsAround(range.last + 1) == groups
    }

    fun isBlank(line: Int): Boolean = textOf(line).isEmpty()

    /** Whether [line] consists of nothing but a comment, which may continue on the next lines. */
    fun isComment(line: Int): Boolean {
        val scannedLine = scanned.getOrNull(line) ?: return false
        return scannedLine.start == LineContext.CODE &&
            scannedLine.code.isBlank() &&
            (scannedLine.commentColumn == startOf(line) || textOf(line).startsWith("/*"))
    }

    /** Text of the comment [line] consists of. */
    fun commentBody(line: Int): String? = if (isComment(line)) syntax.extractCommentBody(textOf(line)) else null

    /** Whether [line] begins with code inside of a string literal: neither the literal's text nor the code around it. */
    fun isInterpolation(line: Int): Boolean {
        val scannedLine = scanned.getOrNull(line) ?: return false
        val start = startOf(line)
        return scannedLine.kinds.getOrNull(start) == ScannedLine.CODE && scannedLine.code[start].isWhitespace()
    }

    /** Whether [line] is part of the one above it because of a backslash there, which only C++ joins in comments, too. */
    fun isSpliced(line: Int): Boolean {
        val above = scanned.getOrNull(line - 1) ?: return false
        val isInComment = above.commentColumn != null && languageId != "cpp"
        return above.end == LineContext.CODE && !isInComment && lines[line - 1].trimEnd().endsWith('\\')
    }

    /**
     * Whether something can be inserted before [line] at all: not into a string or comment, a line continued by a
     * backslash, or the code inside of a string literal, whose structure is not known.
     */
    fun acceptsCode(line: Int): Boolean {
        val probe = lines.subList(0, line) + "x" + lines.subList(line, lines.size)
        return !isSpliced(line) && CommentScanner.scan(probe, syntax)[line].code == "x"
    }

    /** Whether [line] is a preprocessor directive or continues one. */
    fun isDirective(line: Int): Boolean = line in directives

    fun isConditional(line: Int): Boolean =
        isDirective(line) && !isSpliced(line) && CONDITIONAL.containsMatchIn(textOf(line))

    /** Whether [line] is an `#if` or a variant of it. */
    fun opensGroup(line: Int): Boolean = isConditional(line) && GROUP_START.containsMatchIn(textOf(line))

    /** Whether [line] begins with the `while` of a `do` loop. */
    fun endsLoop(line: Int): Boolean = line in loopEnds

    /** Whether there is nothing but comments and white space on [line]. */
    fun hasNoCode(line: Int): Boolean = isWithoutCode.getOrElse(line) { true }

    /** First line of code or preprocessor directive within [range]. */
    fun firstCodeLine(range: IntRange): Int? = range.firstOrNull { !hasNoCode(it) }

    /** First line of code or preprocessor directive from [line] on. */
    fun nextCodeLine(line: Int): Int? = firstCodeLine(line..lines.lastIndex)

    /** Last line of code or preprocessor directive up to [line]. */
    fun lastCodeLine(line: Int): Int? = (line downTo 0).firstOrNull { !hasNoCode(it) }

    /** Whether [line] is among the arguments of a Rust macro, which can give its own meaning to anything in them. */
    fun isInMacro(line: Int): Boolean =
        languageId == "rust" && generateSequence(bracketAround(line)) { it.outer }
            .any { MACRO.containsMatchIn(codeOf(it.line).take(it.column)) }

    /** Whether the gap in front of [line] is between the directives that keep a C++ header from being included twice. */
    fun isInIncludeGuard(line: Int): Boolean = includeGuard != null && line in includeGuard.first + 2..includeGuard.last

    /** Last character of code within [range], not counting comments and preprocessor directives. */
    fun lastCharacter(range: IntRange): CodeCharacter? {
        for (line in range.reversed()) {
            val code = if (hasNoCode(line) || isDirective(line)) "" else codeOf(line)
            if (code.isNotEmpty()) return CodeCharacter(line, code.lastIndex, code.last())
        }
        return null
    }

    /** Code of [line] without comments and the contents of string literals, of which the closing quote is left. */
    fun codeOf(line: Int): String {
        val scannedLine = scanned.getOrNull(line) ?: return ""
        val text = lines[line]
        val end = text.indices.lastOrNull { scannedLine.kinds[it] != ScannedLine.COMMENT && !text[it].isWhitespace() }
            ?: return ""
        val isLiteral = scannedLine.kinds[end] == ScannedLine.LITERAL
        return if (isLiteral) scannedLine.code.take(end) + text[end] else scannedLine.code.take(end + 1).trimEnd()
    }

    /** Code of [line] and the next ones, to recognize a declaration even if its modifiers stand on lines of their own. */
    fun headOf(line: Int): String = (line until line + HEAD_LINES).joinToString("\n", transform = ::codeOf).trim()

    /** The code closest above [line], or an empty string if there is a blank line in between. */
    fun codeAbove(line: Int): String = previousCodeLine(line, stopsAtBlank = true)?.let(::codeOf).orEmpty()

    /** The code closest above [line], whatever is in between. */
    fun codeBefore(line: Int): String = previousCodeLine(line)?.let(::codeOf).orEmpty()

    /** The bracket closed by the last character of code on [line], if it closes one. */
    fun bracketClosedBy(line: Int): Bracket? {
        val code = codeOf(line)
        var bracket = bracketAround(line)
        for ((column, char) in code.dropLast(1).withIndex()) {
            if (char in OPENING) bracket = Bracket(line, column, char, bracket)
            if (char in CLOSING) bracket = bracket?.outer
        }
        return bracket.takeIf { code.takeLast(1) in setOf(")", "]", "}") }
    }

    /** Closest line of code above [line] that is no directive; with [stopsAtBlank], there must be no blank line in between. */
    fun previousCodeLine(line: Int, stopsAtBlank: Boolean = false): Int? {
        for (above in line - 1 downTo 0) {
            if (isBlank(above) && stopsAtBlank) return null
            if (!hasNoCode(above) && !isDirective(above)) return above
        }
        return null
    }

    /**
     * What stands in front of [bracket], beginning with the character that ends the statement above it or opens the scope
     * it is in: `} else`, `( function()`, or `; class A extends B`. The contents of other brackets are left out.
     */
    fun headerOf(bracket: Bracket): String {
        val reversed = StringBuilder()
        var nested = 0
        for (line in bracket.line downTo 0) {
            val code = if (isDirective(line)) "" else scanned[line].code
            val end = if (line == bracket.line) bracket.column else code.length
            if (code.take(end).isBlank()) continue
            for (column in end - 1 downTo 0) {
                val char = code[column]
                val opens = char in OPENING
                if (nested == 0) {
                    // Type arguments, JSX attributes, and the subject of a Rust "match" may end with a brace, too
                    val isInHeader = if (reversed.isBlank()) line == bracket.line else reversed.trimEnd().last() == '>'
                    val endsStatement = char == ';' || (char == '}' && !isInHeader)
                    reversed.append(char)
                    if (opens || endsStatement) return normalize(reversed.reversed())
                }
                if (char in CLOSING) nested++ else if (opens) nested--
                if (opens && nested == 0) reversed.append(char)
            }
            if (nested == 0) {
                if (languageId in LINE_BASED && beginsStatement(line, reversed.reversed())) break
                reversed.append(' ')
            }
        }
        return normalize(reversed.reversed())
    }

    /** Line of the first semicolon that is directly in the scope [bracket] opens. */
    fun semicolonIn(bracket: Bracket): Int? {
        var nested = 0
        for (line in bracket.line..lines.lastIndex) {
            val code = scanned[line].code
            for (char in if (line == bracket.line) code.drop(bracket.column + 1) else code) {
                if (char in OPENING) nested++ else if (char in CLOSING) nested--
                if (nested < 0) return null
                if (char == ';' && nested == 0) return line
            }
        }
        return null
    }

    /** Whether nothing above [line] belongs to [header], which it begins with, in a language without semicolons. */
    private fun beginsStatement(line: Int, header: CharSequence): Boolean {
        val above = codeAbove(line).trim()
        val text = header.trim()
        val isContinued =
            LEADING_OPERATOR.containsMatchIn(text) || HEADER_CLAUSE.containsMatchIn(text) || text.startsWith('>')
        val isExpected = OPEN_END.containsMatchIn(above) || UNFINISHED.containsMatchIn(above)
        val isConstructor = languageId == "kotlin" &&
            KOTLIN_CONSTRUCTOR.containsMatchIn(text) &&
            above.isNotEmpty() && above.last() !in "{}"
        return !isContinued && !isExpected && !isConstructor
    }

    private fun findDirectives(): Set<Int> {
        val found = mutableSetOf<Int>()
        for (line in lines.indices) {
            val isStart = startsInCode(line) && DIRECTIVE.containsMatchIn(textOf(line))
            if (if (isSpliced(line)) line - 1 in found else isStart) found.add(line)
        }
        return found
    }

    /** Brackets before an open `#if` and, once it is over, at the end of its first branch. */
    private class Group(val before: Bracket?) {
        var isFirstOver = false
        var after: Bracket? = null
    }

    private fun findBrackets() {
        val open = ArrayDeque<Group>()
        var bracket: Bracket? = null
        for ((line, scannedLine) in scanned.withIndex()) {
            var lowest = bracket?.depth ?: 0
            for ((column, char) in (if (isDirective(line)) "" else scannedLine.code).withIndex()) {
                if (char in OPENING) {
                    bracket = Bracket(line, column, char, bracket)
                } else if (char in CLOSING) {
                    lowest = minOf(lowest, (bracket?.depth ?: 0) - 1)
                    bracket = bracket?.outer
                }
            }
            val group = open.lastOrNull()
            if (opensGroup(line)) {
                open.addLast(Group(before = bracket))
            } else if (isConditional(line) && group != null) {
                // Several branches may open the same bracket, so only the first one counts
                if (!group.isFirstOver) group.after = bracket
                group.isFirstOver = true
                val isEnd = GROUP_END.containsMatchIn(textOf(line))
                bracket = if (isEnd) group.after else group.before
                if (isEnd) open.removeLast()
            }
            lowestDepths[line] = lowest
            brackets[line + 1] = bracket
            groups[line + 1] = open.size
        }
    }

    private fun findIncludeGuard(): IntRange? {
        val start = nextCodeLine(0) ?: return null
        val end = lastCodeLine(lines.lastIndex) ?: return null
        if (!opensGroup(start) || !INCLUDE_GUARD.containsMatchIn(textOf(start))) return null
        val isDefined = nextCodeLine(start + 1) == start + 1 && isDirective(start + 1)
        val isAround = groupsAround(end + 1) == 0 && (start + 1..end).all { groupsAround(it) > 0 }
        return (start..end).takeIf { isDefined && isAround }
    }

    private fun findLoopEnds(): Set<Int> {
        val found = mutableSetOf<Int>()
        // Number of open brackets around each "do" whose "while" has not been found yet
        val loops = ArrayDeque<Int>()
        var depth = 0
        var previous = ""
        for ((line, scannedLine) in scanned.withIndex()) {
            for (match in TOKEN.findAll(scannedLine.code)) {
                val token = match.value
                if (token in OPENING) depth++ else if (token in CLOSING) depth--
                if (token == "do" && previous != ".") {
                    loops.addLast(depth)
                } else if (token == "while" && previous != "do") {
                    while (loops.isNotEmpty() && loops.last() > depth) loops.removeLast()
                    if (loops.lastOrNull() == depth) {
                        loops.removeLast()
                        if (scannedLine.code.take(match.range.first).isBlank()) found.add(line)
                    }
                }
                previous = token
            }
        }
        return found
    }

    companion object {
        /** Only matters in files mixing tabs with spaces: as in GNU sources and Python, a tab reaches to a multiple of this. */
        private const val TAB_WIDTH = 8

        /** Lines among which a declaration has to get to its keyword. */
        private const val HEAD_LINES = 4
        private const val OPENING = "([{"
        private const val CLOSING = ")]}"

        /** Conditional compilation: `#if`, its branches, and `#endif`. */
        private val CONDITIONAL = Regex("""^#[ \t]*(?:if|ifdef|ifndef|elif|elifdef|elifndef|else|endif)\b""")
        private val GROUP_START = Regex("""^#[ \t]*if""")
        private val GROUP_END = Regex("""endif\b""")
        private val DIRECTIVE = Regex("""^#[ \t]*[a-z]+\b""")

        /** Beginning of the directives that keep a C++ header from being included twice. */
        private val INCLUDE_GUARD = Regex("""^#[ \t]*(?:ifndef|if[ \t]*!)""")

        /** Start of a line that continues the expression above it. Not `::name` in C++, `1..<n`, or spread elements. */
        val LEADING_OPERATOR = Regex("""^(?:\.(?!\.\.)|\?|:(?!:)|,|=|&&|\|\||->|[-+*/%&|^<>] )""")

        /** Wrapped part of the header of a declaration, but not a variable or function of that name. */
        val HEADER_CLAUSE =
            Regex("""^(?:where|extends|implements|permits|throws|requires)\b(?!\(|[ \t]*[=.:,;)])|^noexcept\b""")

        /** End of a line whose expression continues on the next one. */
        val UNFINISHED = Regex(
            """(?:[=/%\\]|::|&&|\|\||(?<!\+)\+|(?<!-)-|[=-]>|\?[^;]*:|(?<![.\w$])(?:else|as|by|extends|implements|in|new|throw))$""",
        )

        /** End of a line that goes on with the next one: a list, or an annotation. */
        private val OPEN_END = Regex("""[,:<]$|^@[\w.:]+(?:\(.*\))?$""")

        /** Constructor in the header of a class. */
        val KOTLIN_CONSTRUCTOR = Regex("""^(?:@\w+(?:\(\))? )*(?:\w+ )*constructor ?\(""")

        /** Call or definition of a Rust macro in front of its arguments. */
        private val MACRO = Regex("""\w!(?:[ \t]*\w+)?[ \t]*$""")

        /** Languages in which a statement with a brace may follow one without a semicolon. */
        private val LINE_BASED = setOf("kotlin", "tsjs")

        /** Languages with `do { ... } while (...)`. */
        private val DO_LOOPS = setOf("cpp", "java", "kotlin", "tsjs")
        private val TOKEN = Regex("""\w+|[^\s\w]""")
        private val WHITE_SPACE = Regex("""\s+""")
        private val SPACE_BEFORE_PARENTHESIS = Regex(""" (?=\()""")

        private fun widthOfIndentation(line: String): Int = indentationOf(line).fold(0) { width, char ->
            if (char == '\t') (width / TAB_WIDTH + 1) * TAB_WIDTH else width + 1
        }

        private fun normalize(header: CharSequence): String =
            header.replace(WHITE_SPACE, " ").trim().replace(SPACE_BEFORE_PARENTHESIS, "")
    }
}
