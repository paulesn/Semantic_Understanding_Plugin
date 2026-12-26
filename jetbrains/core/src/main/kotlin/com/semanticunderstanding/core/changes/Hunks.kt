package com.semanticunderstanding.core.changes

/** Former lines and those that have taken their place, each from its start up to its end, which is not included. */
internal data class Hunk(val formerStart: Int, val formerEnd: Int, val start: Int, val end: Int) {
    val isOneSided: Boolean get() = formerStart == formerEnd || start == end
    val isEmpty: Boolean get() = formerStart == formerEnd && start == end
}

/** Where a former line is now. */
internal sealed interface Place {
    /** It is the same as the current one with this index. */
    data class SameLine(val line: Int) : Place

    /** It has been replaced by the lines of the hunk with this index. */
    data class Replaced(val hunk: Int) : Place
}

/** Compares two texts line by line. */
internal class Hunks private constructor(private val former: List<String>, private val current: List<String>) {

    private val hunks = mutableListOf<Hunk>()

    private fun compare(whole: Hunk, depth: Int) {
        var (formerStart, formerEnd, start, end) = whole
        while (formerStart < formerEnd && start < end && former[formerStart] == current[start]) {
            formerStart++
            start++
        }
        while (formerStart < formerEnd && start < end && former[formerEnd - 1] == current[end - 1]) {
            formerEnd--
            end--
        }
        val hunk = Hunk(formerStart, formerEnd, start, end)
        val anchors = if (hunk.isOneSided || depth == MAX_DEPTH) emptyList() else findAnchors(hunk)
        if (anchors.isNotEmpty()) {
            var nextFormer = formerStart
            var next = start
            for (anchor in anchors) {
                compare(Hunk(nextFormer, anchor.formerLine, next, anchor.line), depth + 1)
                nextFormer = anchor.formerLine + 1
                next = anchor.line + 1
            }
            compare(Hunk(nextFormer, formerEnd, next, end), depth + 1)
        } else if (hunk.isOneSided || (formerEnd - formerStart).toLong() * (end - start) > MAX_COMPARISONS) {
            if (!hunk.isEmpty) hunks += hunk
        } else {
            compareEachLine(hunk)
        }
    }

    /** Finds the longest sequence of lines that occur exactly once on both sides of [hunk] and are in the same order in both. */
    private fun findAnchors(hunk: Hunk): List<Anchor> {
        val formerCounts = former.subList(hunk.formerStart, hunk.formerEnd).groupingBy { it }.eachCount()
        val counts = current.subList(hunk.start, hunk.end).groupingBy { it }.eachCount()
        val formerLines = (hunk.formerStart until hunk.formerEnd).associateBy { former[it] }
        // For each length, the sequence ending as early as possible in the former text
        val ends = mutableListOf<Anchor>()
        for (line in hunk.start until hunk.end) {
            val key = current[line]
            val formerLine = formerLines[key] ?: continue
            if (formerCounts[key] != 1 || counts[key] != 1) continue
            val length = -(ends.binarySearchBy(formerLine) { it.formerLine } + 1)
            val anchor = Anchor(formerLine, line, ends.getOrNull(length - 1))
            if (length < ends.size) ends[length] = anchor else ends += anchor
        }
        return generateSequence(ends.lastOrNull()) { it.previous }.toList().asReversed()
    }

    /** Two lines that belong together. */
    private class Anchor(val formerLine: Int, val line: Int, val previous: Anchor?)

    /** Leaves as many lines as possible out of [hunk]. */
    private fun compareEachLine(hunk: Hunk) {
        val (formerStart, formerEnd, start, end) = hunk
        // For each pair of lines, how many can be left out from there on
        val same = Array(formerEnd - formerStart + 1) { IntArray(end - start + 1) }
        fun sameFrom(formerLine: Int, line: Int) = same[formerLine - formerStart][line - start]
        for (formerLine in formerEnd - 1 downTo formerStart) {
            for (line in end - 1 downTo start) {
                same[formerLine - formerStart][line - start] =
                    if (former[formerLine] == current[line]) {
                        sameFrom(formerLine + 1, line + 1) + 1
                    } else {
                        maxOf(sameFrom(formerLine + 1, line), sameFrom(formerLine, line + 1))
                    }
            }
        }
        var formerLine = formerStart
        var line = start
        fun isSame() = formerLine < formerEnd && line < end && former[formerLine] == current[line]
        while (formerLine < formerEnd || line < end) {
            val first = formerLine
            val firstNew = line
            while ((formerLine < formerEnd || line < end) && !isSame()) {
                val isFormerNext = line == end || (formerLine < formerEnd && sameFrom(formerLine + 1, line) >= sameFrom(formerLine, line + 1))
                if (isFormerNext) formerLine++ else line++
            }
            Hunk(first, formerLine, firstNew, line).takeUnless { it.isEmpty }?.let(hunks::add)
            while (isSame()) {
                formerLine++
                line++
            }
        }
    }

    companion object {
        /** Texts made of the same lines over and over again may have to be divided many times. */
        private const val MAX_DEPTH = 50

        /**
         * Up to this product of their numbers, lines without anything unique are compared one by one. Beyond, they count as one
         * place.
         */
        private const val MAX_COMPARISONS = 250_000

        /** Returns the places that differ between two texts, in ascending order. The lines between them are the same. */
        fun between(former: List<String>, current: List<String>): List<Hunk> {
            val comparison = Hunks(former, current)
            comparison.compare(Hunk(0, former.size, 0, current.size), depth = 0)
            return comparison.hunks
        }

        /** Returns the places of all [lineCount] former lines. */
        fun placesIn(hunks: List<Hunk>, lineCount: Int): List<Place> {
            val places = ArrayList<Place>(lineCount)
            var offset = 0
            for ((index, hunk) in hunks.withIndex()) {
                while (places.size < hunk.formerStart) places += Place.SameLine(places.size + offset)
                while (places.size < hunk.formerEnd) places += Place.Replaced(index)
                offset = hunk.end - hunk.formerEnd
            }
            while (places.size < lineCount) places += Place.SameLine(places.size + offset)
            return places
        }
    }
}
