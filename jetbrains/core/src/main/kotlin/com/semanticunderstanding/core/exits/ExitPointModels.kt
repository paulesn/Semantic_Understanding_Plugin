package com.semanticunderstanding.core.exits

import com.semanticunderstanding.core.lang.SemanticBlockFactory

/**
 * Category of a construct that leaves, re-enters, or suspends the surrounding control flow.
 *
 * @property displayName Human-readable name shown in gutter tooltips.
 * @property iconPath Classpath location of the 12x12 gutter icon.
 * @property isSuspension `true` when control flow resumes afterwards (`await`, `yield`), as opposed to a
 *   real exit. Suspension points can be hidden separately in Settings.
 */
enum class ExitPointKind(
    val displayName: String,
    val iconPath: String,
    val isSuspension: Boolean = false,
) {
    RETURN("Early return", "/icons/exits/return.svg"),
    THROW("Throws", "/icons/exits/throw.svg"),
    PROPAGATE("Propagates error", "/icons/exits/propagate.svg"),
    BREAK("Breaks out", "/icons/exits/break.svg"),
    CONTINUE("Continues loop", "/icons/exits/continue.svg"),
    GOTO("Jumps", "/icons/exits/goto.svg"),
    FINALLY("Always runs on exit", "/icons/exits/finally.svg"),
    YIELD("Yields", "/icons/exits/yield.svg", isSuspension = true),
    AWAIT("Suspends", "/icons/exits/await.svg", isSuspension = true),
}

/**
 * A single exit or suspension point in a source file.
 *
 * @property line 0-based line containing the construct's keyword or operator.
 * @property offset Absolute document offset of that keyword or operator.
 * @property kind Category used for the gutter icon.
 * @property label Short source-like text shown in the tooltip (e.g., `return Err(e)`, `break 'outer`, `foo()?`).
 */
data class ExitPoint(
    val line: Int,
    val offset: Int,
    val kind: ExitPointKind,
    val label: String,
) {
    companion object {
        private const val MAX_LABEL_LENGTH = 60

        /** Collapses whitespace in [source] and clips it to a tooltip-friendly length. */
        fun labelOf(source: String): String =
            SemanticBlockFactory.ellipsized(source.replace(Regex("\\s+"), " ").trim(), MAX_LABEL_LENGTH)
    }
}
