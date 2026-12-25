package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.CommentSyntax

/** What becomes of an attempt to move a block: a [BlockMovePlan] or a [MoveObstacle]. */
sealed interface MoveOutcome

/**
 * Reasons not to move a block.
 *
 * @property message Explanation shown to the user.
 */
enum class MoveObstacle(val message: String) : MoveOutcome {
    RESULT("The last expression is the result of the code around it and has to stay last."),
    INSEPARABLE("This block is part of a larger statement and cannot be moved on its own."),
    NO_GAP("A block cannot be placed there because it would split a statement."),
    UNSUITABLE("This kind of code cannot be placed there."),
    ONLY("This block is the only code in its scope, which must not become empty."),
}

/**
 * Plans moves that leave correct code behind: a block is only taken out of and put into lists of statements, members, or
 * the like as a whole, and the separators of such a list stay between its items.
 */
object BlockMovement {

    /**
     * Plans moving the block on the lines [block] to [target]. Dropped between code and the comments or annotations
     * above it, the block ends up in front of these.
     *
     * @return `null` if the block is there already.
     */
    fun planDrop(source: MovableSource, block: IntRange, target: DropTarget): MoveOutcome? {
        val code = source.code
        val scope = ScopeLines(source, block)
        val moved = scope.movedLines
        if (isInPlace(code, moved, target.insertLine)) return null
        if (!scope.isSeparable) return MoveObstacle.INSEPARABLE
        val place = DropPlace.of(source, target, scope) ?: return MoveObstacle.NO_GAP
        if (isInPlace(code, moved, place.insertLine)) return null

        val leavesGuard = code.isInIncludeGuard(moved.first) != code.isInIncludeGuard(place.insertLine)
        return when {
            !keepsHeader(code, scope, place) || leavesGuard -> MoveObstacle.UNSUITABLE
            place.item != null && scope.isShared(place.item) -> planWithinScope(source, scope, place.insertLine)
            else -> planIntoScope(source, scope, place)
        }
    }

    /** Whether only blank lines separate the block from [insertLine]. */
    private fun isInPlace(code: CodeLines, moved: IntRange, insertLine: Int): Boolean {
        val between = if (insertLine > moved.last) moved.last + 1 until insertLine else insertLine until moved.first
        return between.all(code::isBlank)
    }

    /** Whether imports, calls of other constructors, and the like still come first with the block of [scope] at [place]. */
    private fun keepsHeader(code: CodeLines, scope: ScopeLines, place: DropPlace): Boolean {
        val moved = scope.movedLines
        val isHeader = code.firstCodeLine(moved)?.let(scope::staysFirst) == true
        if (!isHeader) return code.nextCodeLine(place.insertLine)?.let { place.item?.staysFirst(it) } != true
        return place.insertLine < moved.first ||
            code.firstCodeLine(moved.last + 1 until place.insertLine)?.let(scope::staysFirst) == true
    }

    /** Moves the block of [scope] without changing its indentation, keeping the separators of a list between its items. */
    private fun planWithinScope(source: MovableSource, scope: ScopeLines, insertLine: Int): MoveOutcome {
        if (!scope.canReach(insertLine) || !scope.canFollow(insertLine)) return MoveObstacle.NO_GAP
        val code = source.code
        val moved = scope.movedLines
        val isDownwards = insertLine > moved.last
        val own = code.lastCharacter(moved)
        val neighbour =
            code.lastCharacter(if (isDownwards) moved.last + 1 until insertLine else insertLine until moved.first)
        var lines = source.lines
        if (own != null && neighbour != null) {
            val (last, other) = if (isDownwards) neighbour to own else own to neighbour
            if (scope.isRemainder(last)) return MoveObstacle.UNSUITABLE
            if (scope.hasSeparators && (last.char == ';' || scope.isLast(last.line))) {
                lines = exchangeSeparators(source, last, other)
            } else if (scope.isResult(last)) {
                return MoveObstacle.RESULT
            }
        }
        return planTo(source, lines, moved, DropTarget(insertLine, scopeLine = null, keepsIndentation = true))
    }

    /** Moves the block of [scope] to [place], which is in another scope, and adopts the indentation there. */
    private fun planIntoScope(source: MovableSource, scope: ScopeLines, place: DropPlace): MoveOutcome {
        val code = source.code
        val moved = scope.movedLines
        val item = place.item
        val own = code.lastCharacter(moved)
        val above = item?.movedLines
            ?.takeIf { place.insertLine > it.last }
            ?.let { code.lastCharacter(it.first until place.insertLine) }
        return when {
            scope.isPart -> MoveObstacle.INSEPARABLE
            item?.isPart == true || !scope.canFollow(place.insertLine) -> MoveObstacle.NO_GAP
            !scope.suits(place.kind, place.insertLine) || code.isInMacro(place.insertLine) -> MoveObstacle.UNSUITABLE
            item != null && scope.escapesFunction(item) -> MoveObstacle.UNSUITABLE
            scope.isOnlyStatement -> MoveObstacle.ONLY
            own != null && scope.isResult(own) || above != null && item.isResult(above) -> MoveObstacle.RESULT
            else -> planTo(source, source.lines, moved, DropTarget(place.insertLine, place.scopeLine))
        }
    }

    /**
     * Adapts the separators when the item ending with [last] is no longer the last one of its list and the one ending with
     * [other] takes its place: that one now ends like the last one did, for example without a comma.
     */
    private fun exchangeSeparators(source: MovableSource, last: CodeCharacter, other: CodeCharacter): List<String> {
        fun separatorOf(end: CodeCharacter): String = if (end.char in ",;") end.char.toString() else ""
        if (last.char == ',') return source.lines
        // In Rust, only the branches of a "match" can do without a comma, and only if they end with a brace
        val required = if (source.languageId == "rust" && last.char != '}') "," else ""
        return source.lines.toMutableList().also { lines ->
            fun replaceSeparator(end: CodeCharacter, separator: String) {
                val start = end.column + if (separatorOf(end).isEmpty()) 1 else 0
                lines[end.line] = lines[end.line].replaceRange(start, end.column + 1, separator)
            }
            replaceSeparator(last, separatorOf(other).ifEmpty { required })
            replaceSeparator(other, separatorOf(last))
        }
    }

    /** Moves the lines [moved] of [lines], the text of [source] with the final separators. */
    private fun planTo(source: MovableSource, lines: List<String>, moved: IntRange, target: DropTarget): MoveOutcome {
        val plan = BlockReorderHelper.planMove(lines, moved, target, source.syntax) ?: return MoveObstacle.NO_GAP
        val result = separateComments(lines, source.syntax, plan, moved)
        if (source.languageId != "tsjs") return result
        val codeAfter = CodeLines(result.applyTo(lines), source.languageId, source.syntax)
        val joinsMore = ScopeKinds.countJoinedStatements(codeAfter) > ScopeKinds.countJoinedStatements(source.code)
        return if (joinsMore) MoveObstacle.UNSUITABLE else result
    }

    /**
     * Adds blank lines where [plan] would put comments directly below others, or code below comments about something else:
     * consecutive comment lines are read as one and describe the code below them.
     */
    private fun separateComments(
        lines: List<String>,
        syntax: CommentSyntax,
        plan: BlockMovePlan,
        moved: IntRange,
    ): BlockMovePlan {
        var result = plan
        if (joinsCommentAbove(result.applyTo(lines), result.moved.first, syntax)) {
            result = result.withBlankLineBefore(result.moved.first)
        }
        val isDownwards = result.moved.first > moved.first
        val closingUp = if (isDownwards) result.replaced.first else result.lineAfterMove(result.replaced.last + 1)
        val wasSeparate = !joinsCommentAbove(lines, moved.last + 1, syntax)
        if (wasSeparate && joinsCommentAbove(result.applyTo(lines), closingUp, syntax)) {
            result = result.withBlankLineBefore(closingUp)
        }
        return result
    }

    /** Whether [line] and the comments directly above it would be read as one comment, or as code and its description. */
    private fun joinsCommentAbove(lines: List<String>, line: Int, syntax: CommentSyntax): Boolean {
        val text = lines.getOrElse(line) { "" }.trim()
        val comment = syntax.extractCommentBody(text)
        val endsScope = comment == null && CLOSING.containsMatchIn(text)
        if (text.isEmpty() || endsScope || (comment != null && SemanticBlockParser.isMarker(comment))) return false
        val isReadApart = comment == null || comment.startsWith("/") || comment.startsWith("!")
        return !(isReadApart && isBelowStep(lines, line, syntax)) &&
            DescriptionPlacement.separatorBefore(line, CommentTemplate.LINE_COMMENT, lines, syntax).isNotEmpty()
    }

    /** Whether the comments directly above [line] are those of a `@step` marker, which do not describe the code below. */
    private fun isBelowStep(lines: List<String>, line: Int, syntax: CommentSyntax): Boolean {
        val marker = lines.subList(0, line).asReversed().asSequence()
            .map { syntax.extractCommentBody(it.trim())?.trim() }
            .firstOrNull { it == null || SemanticBlockParser.isMarker(it) }
        return marker != null && SemanticBlockParser.opensDescription(marker)
    }

    /** End of a scope. */
    private val CLOSING = Regex("""^(?:[)\]}]|</)""")
}
