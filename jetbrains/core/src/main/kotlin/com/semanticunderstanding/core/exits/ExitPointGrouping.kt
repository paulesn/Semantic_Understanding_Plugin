package com.semanticunderstanding.core.exits

import com.intellij.openapi.util.text.StringUtil

/**
 * All exit points sharing one source line, shown as a single gutter icon.
 *
 * @property line 0-based source line.
 * @property exits The line's exit points in source order (never empty).
 * @property primary The exit whose [ExitPoint.kind] determines the icon.
 */
data class ExitMarker(
    val line: Int,
    val exits: List<ExitPoint>,
    val primary: ExitPoint,
)

/**
 * Pure logic turning the [ExitPoint]s of a file into one gutter marker per line.
 */
object ExitPointGrouping {

    /**
     * Kinds ordered by how far control leaves the current position: abandoning the function comes before
     * leaving a loop, and suspension points (which resume right here) come last.
     */
    private val SEVERITY_ORDER = listOf(
        ExitPointKind.THROW,
        ExitPointKind.RETURN,
        ExitPointKind.PROPAGATE,
        ExitPointKind.GOTO,
        ExitPointKind.BREAK,
        ExitPointKind.CONTINUE,
        ExitPointKind.FINALLY,
        ExitPointKind.YIELD,
        ExitPointKind.AWAIT,
    )

    /**
     * Groups [exitPoints] by line, ordered by line. The most severe exit of a line becomes
     * [ExitMarker.primary]; among equally severe ones the first in source order wins.
     *
     * @param includeSuspensions Whether `await`/`yield` style suspension points are kept.
     */
    fun group(exitPoints: List<ExitPoint>, includeSuspensions: Boolean): List<ExitMarker> =
        exitPoints
            .filter { includeSuspensions || !it.kind.isSuspension }
            .sortedBy { it.offset }
            .groupBy { it.line }
            .toSortedMap()
            .map { (line, exits) ->
                ExitMarker(line, exits, primary = exits.minBy { SEVERITY_ORDER.indexOf(it.kind) })
            }

    /**
     * Builds the HTML tooltip for [exits]: one row per exit in source order, listing exits that read exactly
     * the same only once.
     */
    fun tooltipHtml(exits: List<ExitPoint>): String =
        exits
            .distinctBy { it.kind to it.label }
            .joinToString(separator = "<br/>", prefix = "<html>", postfix = "</html>") { exit ->
                "<b>${StringUtil.escapeXmlEntities(exit.kind.displayName)}</b>&nbsp; " +
                    "<code>${StringUtil.escapeXmlEntities(exit.label)}</code>"
            }
}
