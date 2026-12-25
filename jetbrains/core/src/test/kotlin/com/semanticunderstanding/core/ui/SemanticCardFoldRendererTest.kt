package com.semanticunderstanding.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SemanticCardFoldRendererTest {

    @Test
    fun computesIndentColumnsForSpacesAndTabs() {
        assertEquals(0, SemanticCardFoldRenderer.computeIndentColumns("fn main() {", tabSize = 4))
        assertEquals(4, SemanticCardFoldRenderer.computeIndentColumns("    if ready {", tabSize = 4))
        assertEquals(8, SemanticCardFoldRenderer.computeIndentColumns("        let x = 1;", tabSize = 4))
        assertEquals(8, SemanticCardFoldRenderer.computeIndentColumns("\t\treturn true;", tabSize = 4))
        assertEquals(6, SemanticCardFoldRenderer.computeIndentColumns("  \tfoo()", tabSize = 4))
    }

    @Test
    fun splitsHeaderAroundSymbolAtIdentifierBoundary() {
        val (prefix, symbol, suffix) = SemanticCardFoldRenderer.splitHeaderAroundSymbol(
            header = "public boolean saveOrder(Order order)",
            symbolName = "saveOrder",
        )
        assertEquals("public boolean ", prefix)
        assertEquals("saveOrder", symbol)
        assertEquals("(Order order)", suffix)
    }

    @Test
    fun wrapCommentLinesRespectsSingleLineDefault() {
        val lines = SemanticCardFoldRenderer.wrapCommentLines(
            summary = "Validates incoming request payload",
            description = "Checks signatures and rejects expired timestamps.",
            hasExplicitDescription = true,
            maxLines = 1,
            maxWidthPx = 200,
            measureWidth = { it.length * 8 },
        )
        assertEquals(1, lines.size)
        assertEquals("Validates incoming reque…", lines[0])
    }

    @Test
    fun wrapCommentLinesExpandsUpToMaxLinesWithDescription() {
        val lines = SemanticCardFoldRenderer.wrapCommentLines(
            summary = "Validates incoming request.",
            description = "Checks HMAC signature.\nRejects expired tokens.\nLogs audit trail.",
            hasExplicitDescription = true,
            maxLines = 3,
            maxWidthPx = 400,
            measureWidth = { it.length * 8 },
        )
        assertEquals(3, lines.size)
        assertEquals("Validates incoming request.", lines[0])
        assertEquals("Checks HMAC signature.", lines[1])
        assertEquals("Rejects expired tokens. …", lines[2])
    }

    @Test
    fun wrapCommentLinesStaysCompactWhenCommentFitsFewerLines() {
        val lines = SemanticCardFoldRenderer.wrapCommentLines(
            summary = "Short summary",
            description = "",
            hasExplicitDescription = true,
            maxLines = 4,
            maxWidthPx = 400,
            measureWidth = { it.length * 8 },
        )
        assertEquals(listOf("Short summary"), lines)
    }
}
