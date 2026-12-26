package com.semanticunderstanding.core.changes

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.fade.isIdentifierPart

/**
 * Looks for each block of the [former] version at its place in the [current] one, as next to new blocks a missing one would go
 * unnoticed if they were only counted. Functions and types may also be found by their name.
 *
 * @param hunks The places that differ.
 * @param isChanged Whether a current block is new or different.
 */
internal class MissingBlocks(
    private val former: TextVersion,
    private val current: TextVersion,
    hunks: List<Hunk>,
    private val isChanged: (SemanticBlock) -> Boolean,
) {
    private val places = Hunks.placesIn(hunks, former.lines.size)
    private val firstLines = former.blocks.map { firstLineOf(it, former) }
    private val blocksAt: Map<Int, List<SemanticBlock>> = current.blocks.groupBy { firstLineOf(it, current) }
    private val replacements = hunks.map(::Replacement)

    /** See [BlockChanges.removed]. */
    val removed: List<String>

    /** See [BlockChanges.isRearranged]. */
    val isRearranged: Boolean

    init {
        val codes = current.blocks.mapTo(HashSet(), current::codeOf)
        val newLines = hunks.flatMapTo(HashSet()) { current.lines.subList(it.start, it.end) }
        val formerNames = QualifiedNames(former)
        val names = QualifiedNames(current)
        val gone = mutableListOf<SemanticBlock>()
        var isAnyMoved = false
        var settledEnd = -1
        for ((index, block) in former.blocks.withIndex()) {
            if (block.endLine <= settledEnd) continue
            val code = former.codeOf(block)
            var state = stateAt(places.getOrNull(firstLines[index]), block, code)
            if (state == State.MISSING && code !in codes) {
                val name = formerNames.of(block)
                // No fewer of that name in the same type than before: it has another first line, or was moved and changed
                if (name != null && names.count(name) >= formerNames.count(name)) state = State.CHANGED
            }
            // That settles it for all blocks inside
            if (state == State.WHOLE || (state == State.MISSING && !isAnyLeftIn(index))) settledEnd = block.endLine
            if (state != State.MISSING) continue
            // One that was only moved must not be called removed
            val isMoved = code in codes || former.lines.getOrNull(firstLines[index]) in newLines
            if (nameOf(block) != null && !isMoved) gone += block else isAnyMoved = true
        }
        removed = gone.map { describe(it, gone, formerNames) }
        isRearranged = isAnyMoved
    }

    /** Whether something inside of a former block is still at its place, for example because only the outer one was renamed. */
    private fun isAnyLeftIn(index: Int): Boolean {
        val endLine = former.blocks[index].endLine
        return (index + 1..former.blocks.lastIndex).asSequence().takeWhile { former.blocks[it].startLine <= endLine }.any {
            former.blocks[it].endLine <= endLine && places.getOrNull(firstLines[it]) is Place.SameLine
        }
    }

    /** Whether a former block is still there with all of its code, with other code, or not at all. */
    private enum class State { WHOLE, CHANGED, MISSING }

    private fun stateAt(place: Place?, block: SemanticBlock, code: String): State = when (place) {
        null -> State.MISSING
        is Place.Replaced -> replacements[place.hunk].take(block, code)
        is Place.SameLine -> {
            val blocks = blocksAt[place.line].orEmpty()
            when {
                blocks.any { current.codeOf(it) == code } -> State.WHOLE
                // If no block begins there, the code cannot be parsed at the moment, or is on a single line without its annotation
                blocks.isEmpty() || blocks.any(isChanged) -> State.CHANGED
                else -> State.MISSING
            }
        }
    }

    /** The lines that have taken the place of others. What was found in them has only taken the place of a single block. */
    private inner class Replacement(hunk: Hunk) {
        private val lines = current.lines.subList(hunk.start, hunk.end).toMutableList()
        private val blocks = (hunk.start until hunk.end).flatMap { blocksAt[it].orEmpty() }

        /** How often each code occurs. Blocks may have been put on a single line. */
        private val codes = (blocks.map(current::codeOf) + lines).groupingBy(::withoutSpace).eachCountTo(HashMap())
        private var unnamedBlocks = blocks.count { nameOf(it) == null && isChanged(it) }

        /** Looks for a former [block] with the given [code]. */
        fun take(block: SemanticBlock, code: String): State {
            val wanted = withoutSpace(code)
            val count = codes[wanted] ?: 0
            if (count > 0) {
                codes[wanted] = count - 1
                return State.WHOLE
            }
            val name = nameOf(block) ?: return if (unnamedBlocks-- > 0) State.CHANGED else State.MISSING
            // The name may be in a line that is no block, but whoever looks for it will find it there
            val index = lines.indexOfFirst { hasWord(it, name) }
            if (index < 0) return State.MISSING
            lines.removeAt(index)
            return State.CHANGED
        }
    }

    /** The names of all functions and types of a file together with the type around them. */
    private class QualifiedNames(version: TextVersion) {
        private val types = HashMap<SemanticBlock, String>()
        private val counts = HashMap<String, Int>()

        init {
            val enclosing = mutableListOf<SemanticBlock>()
            for (block in version.blocks.filter { nameOf(it) != null }) {
                while (enclosing.isNotEmpty() && enclosing.last().endLine < block.endLine) enclosing.removeLast()
                enclosing.lastOrNull()?.let { types[block] = nameOf(it).orEmpty() }
                enclosing += block
                counts.merge(of(block).orEmpty(), 1, Int::plus)
            }
        }

        fun of(block: SemanticBlock): String? {
            // An implementation shares the name of its type
            val name = (if (block.kind == SemanticBlockKind.IMPL) block.header else null) ?: nameOf(block) ?: return null
            return listOf(block.kind.name, typeAround(block).orEmpty(), name).joinToString("\n").takeIf { nameOf(block) != null }
        }

        fun typeAround(block: SemanticBlock): String? = types[block]

        fun count(name: String): Int = counts[name] ?: 0
    }

    /** The name of a removed [block], with more than that if there are others of the same name. */
    private fun describe(block: SemanticBlock, removed: List<SemanticBlock>, names: QualifiedNames): String {
        val name = nameOf(block).orEmpty()
        val header = block.header ?: name
        if (block.kind == SemanticBlockKind.IMPL) return header
        if ((removed + current.blocks).none { it !== block && nameOf(it) == name }) return name
        return header + names.typeAround(block)?.let { " in $it" }.orEmpty()
    }

    /** Index of the line on which the code of [block] begins: that with its name if it has one, or else that below its comment. */
    private fun firstLineOf(block: SemanticBlock, version: TextVersion): Int {
        val start = version.lineNumbers.binarySearch(block.annotationTargetLine).let { if (it < 0) -(it + 1) else it }
        val name = nameOf(block) ?: return start
        return (start until version.lines.size)
            .takeWhile { version.lineNumbers[it] <= block.endLine }
            .firstOrNull { hasWord(version.lines[it], name) } ?: start
    }

    private companion object {
        val spaceRegex = Regex("[ \\t-\\r]+")

        /** The name by which the user knows [block] if it is a function or type. */
        fun nameOf(block: SemanticBlock): String? = block.symbolName?.takeIf { block.isTwoLineCard }

        /** Whether [text] contains [word] on its own rather than as a part of another one. */
        fun hasWord(text: String, word: String): Boolean =
            generateSequence(text.indexOf(word)) { text.indexOf(word, it + 1) }.takeWhile { it >= 0 }.any { start ->
                listOf(start - 1, start + word.length).none { text.getOrNull(it)?.let(::isIdentifierPart) == true }
            }

        fun withoutSpace(code: String): String = code.replace(spaceRegex, "")
    }
}
