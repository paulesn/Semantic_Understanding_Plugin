package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.editor.DescriptionPlacement.indentationOf

/**
 * A place between two statements, or other items of a scope, where a block can be put.
 *
 * @property insertLine Line the block is inserted before.
 * @property scopeLine Line whose indentation the block adopts, see [DropTarget.scopeLine].
 * @property kind What the scope consists of.
 * @property item The item next to the place, if the scope has any.
 */
internal class DropPlace private constructor(
    val insertLine: Int,
    val scopeLine: Int?,
    val kind: ScopeKind,
    val item: ScopeLines?,
) {

    companion object {
        /**
         * Returns the place [target] stands for when [moved] is dropped there, or `null` if that is in the middle of a
         * statement, string, or comment.
         */
        fun of(source: MovableSource, target: DropTarget, moved: ScopeLines): DropPlace? = when {
            target.scopeLine == null -> GapFinder(source, moved).find(target.insertLine)
            target.insertLine <= target.scopeLine -> aboveCard(source, target.scopeLine)
            else -> belowCard(source, target.scopeLine until target.insertLine)
        }

        private fun aboveCard(source: MovableSource, line: Int): DropPlace? {
            val block = source.blocks.filter { it.startLine == line }.maxByOrNull { it.lineCount }
            val card = ScopeLines(source, line..(block?.endLine ?: line))
            // Nothing follows directly on a block that is the beginning of a statement, but something can precede it
            if (!card.isStart) return null
            return DropPlace(card.lineBefore(line), card.alignedLine, card.kind, card)
        }

        private fun belowCard(source: MovableSource, lines: IntRange): DropPlace? {
            val card = ScopeLines(source, lines)
            if (!card.isSeparable) return null
            return DropPlace(card.lineAfter(lines.last), card.alignedLine, card.kind, card)
        }
    }

    /** Finds places between lines of visible code for [moved]. */
    private class GapFinder(private val source: MovableSource, private val moved: ScopeLines) {
        private val code = source.code
        private val isCase = moved.kind == ScopeKind.CASES

        fun find(line: Int): DropPlace? {
            if (!code.acceptsCode(line)) return null
            if (!moved.canLeave && moved.endsAt(line)) return DropPlace(line, null, moved.kind, moved)

            val next = (line..code.lines.lastIndex).firstOrNull { !code.isBlank(it) }
                ?: return findSuiteAbove(line, next = null) ?: endOfSection(line, end = null)
            if (code.isIndentationBased && BlockReorderHelper.isClause(code.textOf(next))) {
                // The block becomes the end of the branch above, unless that is a single line or followed by a comment
                val above = (line - 1 downTo 0).firstOrNull { !code.isBlank(it) }
                val isBelowSuite = above != null && code.indentOf(above) > code.indentOf(next)
                return if (isBelowSuite) DropPlace(line, null, ScopeKind.CODE, item = null) else null
            }
            // Comments can be indented at will, unless they are the last lines of an indented suite
            val anchor = code.nextCodeLine(next)
                ?.takeUnless { code.isIndentationBased && code.indentOf(it) < code.indentOf(next) }
                ?: next
            val parent = source.blockAroundGap(line)
            findSuiteAbove(line, anchor)?.let { return it }
            val item = ScopeLines(source, anchor..ScopeLines(source, anchor..anchor, parent).annotatedLine(anchor), parent)
            return when {
                endsScope(anchor) -> endOfSection(line, anchor)
                !isCase && isLabel(anchor, item) -> endOfSection(minOf(line, item.lineBefore(anchor)), anchor)
                item.isFixed(next) || item.isContinued(anchor) || !item.isStart -> null
                // Comments above a marker belong to the code above them
                code.isComment(next) && item.isFence(next) -> DropPlace(line, null, item.kind, item)
                else -> DropPlace(minOf(line, item.lineBefore(anchor)), null, item.kind, item)
            }
        }

        /**
         * The place at the end of the suite above [line] that the block becomes part of in an indentation-based language, or
         * `null` if it will be indented like the line of code [next] instead.
         */
        private fun findSuiteAbove(line: Int, next: Int?): DropPlace? {
            if (!code.isIndentationBased) return null
            val (first, last) = moved.movedLines.first to moved.movedLines.last
            val indent = BlockReorderHelper.inferTargetIndentation(code.lines, line, first, last, code.syntax) ?: return null
            if (next != null && indent == indentationOf(code.lines[next])) return null
            val aligned = linesInBrackets(line)
                .takeWhile { indentationOf(code.lines[it]).length >= indent.length }
                .firstOrNull { indentationOf(code.lines[it]) == indent }
                ?: return null
            val lines = ScopeLines(source, aligned..aligned)
            val start = lines.statementStart(aligned) ?: aligned
            return ScopeLines(source, start..start).let { DropPlace(line, null, it.kind, it) }
        }

        private fun endsScope(line: Int): Boolean {
            val isOtherBranch = code.isConditional(line) && !code.opensGroup(line)
            return isOtherBranch || code.textOf(line).first() in ")]}" || code.textOf(line) == ";" || isClosingTag(line)
        }

        private fun isClosingTag(line: Int): Boolean = code.languageId == "tsjs" && code.textOf(line).startsWith("</")

        private fun isLabel(line: Int, item: ScopeLines): Boolean =
            ScopeKinds.isCaseLabel(code, line) || (!code.hasNoCode(line) && item.isFence(line))

        /**
         * The place before [line], the end of a scope or of a section of it, which is delimited by the line [end]. Returns
         * `null` if the last statement goes on behind that.
         */
        private fun endOfSection(line: Int, end: Int?): DropPlace? {
            val parent = source.blockAroundGap(line)
            val bracket = code.bracketAround(line)
            val isMarkup = end != null && isClosingTag(end)
            val aligned = linesInBrackets(line)
                .takeWhile { !isMarkup || code.indentOf(it) > code.indentOf(end) }
                .filter { if (ScopeKinds.isCaseLabel(code, it)) isCase else !isOtherLabel(it, parent) }
                .minByOrNull(code::indentOf)
            if (aligned != null) {
                val lines = ScopeLines(source, aligned..aligned, parent)
                val start = lines.statementStart(aligned)
                if (start == null && lines.isContinued(aligned)) return null
                val item = ScopeLines(source, (start ?: aligned)..(start ?: aligned), parent)
                // Something like a return type can depend on the branch
                if (end != null && code.isConditional(end) && !item.isBelowStatement(line)) return null
                return DropPlace(line, null, item.kind, item)
            }
            val kind = when {
                isMarkup -> ScopeKind.MARKUP
                bracket != null -> ScopeKinds.kindInBracket(code, bracket, line, isCase || !isInBranch(line))
                code.isIndentationBased -> ScopeKind.CODE
                else -> ScopeKind.FILE
            }
            return DropPlace(line, null, kind, item = null)
        }

        private fun isOtherLabel(line: Int, parent: SemanticBlock?): Boolean =
            code.codeOf(line).endsWith(":") && ScopeLines(source, line..line, parent).isLabel(line)

        /** Whether the statements above [line] in a `switch` belong to a label, and not to an arrow. */
        private fun isInBranch(line: Int): Boolean {
            val label = linesInBrackets(line).firstOrNull { ScopeKinds.isCaseLabel(code, it) }
            return label != null && !ScopeKinds.isArrow(code, label)
        }

        /** Lines of code above [line] that begin directly in the brackets around it, from the bottom to the top. */
        private fun linesInBrackets(line: Int): Sequence<Int> {
            val bracket = code.bracketAround(line)
            val constants = bracket?.let { ScopeKinds.endOfConstants(code, it) }?.takeIf { it < line } ?: -1
            return (line - 1 downTo constants + 1).asSequence()
                .takeWhile { code.depthOf(it) >= code.depthOf(line) }
                .filter { above ->
                    code.bracketAround(above) === bracket &&
                        code.groupsAround(above) == code.groupsAround(line) &&
                        code.startsInCode(above) &&
                        !code.hasNoCode(above) &&
                        !code.isDirective(above) &&
                        !code.isInterpolation(above)
                }
        }
    }
}
