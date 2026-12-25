package com.semanticunderstanding.core.freshness

/**
 * Judges blocks that do not yet have an entry in [SemanticHashStore] by the output of [GitBlameProcess].
 *
 * Compares the newest `author-time` among the lines of code against the newest `author-time` among the lines of the
 * description (treating uncommitted local edits `00000000...` as newer than any commit).
 */
object GitBlameFreshnessProvider {

    private val headerLineRegex = Regex("""^([0-9a-f]{40,})\s+\d+\s+(\d+)(?:\s+\d+)?$""")

    /**
     * Evaluates freshness from 1-based [lineTimestamps] for the 0-based lines of a description and the code it describes.
     *
     * Returns [FreshnessStatus.STALE] when the newest timestamp of the [codeLines] is strictly greater than that of the
     * [commentRange]; otherwise [FreshnessStatus.FRESH].
     *
     * @param codeLines See [BlockContentHasher.codeLineFinder]. Comments on parts of the code must not be among them, as
     *   adding one says nothing about the description.
     */
    fun evaluateFreshness(
        lineTimestamps: Map<Int, Long>,
        commentRange: IntRange,
        codeLines: Iterable<Int>,
    ): FreshnessStatus {
        val maxCommentTime = newestTime(lineTimestamps, commentRange) ?: return FreshnessStatus.FRESH
        // Lines of the description may contain code, too, but whoever changed one has seen the other
        val maxCodeTime = newestTime(lineTimestamps, codeLines - commentRange) ?: return FreshnessStatus.FRESH

        return if (maxCodeTime > maxCommentTime) FreshnessStatus.STALE else FreshnessStatus.FRESH
    }

    /** When the 0-based [lines] were last changed, `null` if they have no history. */
    fun newestTime(lineTimestamps: Map<Int, Long>, lines: Iterable<Int>): Long? =
        lines.mapNotNull { lineTimestamps[it + 1] }.maxOrNull()

    /**
     * Parses `git blame --porcelain` output, which describes every commit only once, into a map of
     * `1-based line number -> epoch seconds`.
     * Uncommitted lines (`0000000000000000000000000000000000000000`) are assigned [Long.MAX_VALUE].
     */
    fun parsePorcelainTimestamps(porcelainOutput: String): Map<Int, Long> {
        val result = HashMap<Int, Long>()
        val timestampsByCommit = HashMap<String, Long>()
        var currentLine: Int? = null
        var currentCommit = ""

        for (rawLine in porcelainOutput.split('\n')) {
            val line = rawLine.trimEnd('\r')
            val headerMatch = headerLineRegex.matchEntire(line)
            if (headerMatch != null) {
                currentCommit = headerMatch.groupValues[1]
                currentLine = headerMatch.groupValues[2].toIntOrNull() ?: continue
                val isUncommitted = currentCommit.all { it == '0' }
                val timestamp = if (isUncommitted) Long.MAX_VALUE else timestampsByCommit[currentCommit]
                if (timestamp != null) result[currentLine] = timestamp
                continue
            }
            if (line.startsWith("author-time ") && currentLine != null && currentLine !in result) {
                val timestamp = line.removePrefix("author-time ").trim().toLongOrNull() ?: continue
                timestampsByCommit[currentCommit] = timestamp
                result[currentLine] = timestamp
            }
        }
        return result
    }
}
