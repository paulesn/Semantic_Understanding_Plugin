package com.semanticunderstanding.core.ui

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.freshness.FreshnessStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticTooltipBuilderTest {

    private val block = SemanticBlock(
        startLine = 2,
        endLine = 9,
        summary = "Reads <all> rows",
        description = "First.\nSecond & last.",
        kind = SemanticBlockKind.RESOURCE,
        depth = 0,
    )

    @Test
    fun listsDetailsOnTheirOwnLinesBeforeTheDescription() {
        val html = SemanticTooltipBuilder.buildBlockTooltip(
            block.copy(details = listOf("Manages: conn, stmt", "Catches: IOException | SQLException")),
            FreshnessStatus.UNKNOWN,
        )
        assertEquals(
            "<html><b>[RESOURCE] Reads &lt;all&gt; rows</b>" +
                "<br/><span style='color:gray;'>Lines 3–10 (8 lines)</span>" +
                "<br/>Manages: conn, stmt<br/>Catches: IOException | SQLException" +
                "<br/><br/>First.<br/>Second &amp; last.</html>",
            html,
        )
    }

    @Test
    fun namesTheSourceOfInheritedDescriptions() {
        val html = SemanticTooltipBuilder.buildBlockTooltip(
            block.copy(hasExplicitDescription = false, externalDescriptionSource = "parser.hpp"),
            FreshnessStatus.UNKNOWN,
            startLine = 12,
        )
        assertTrue(html.contains("Description from parser.hpp"))
        assertTrue(html.contains("Lines 13–20"))
    }

    @Test
    fun mentionsFreshnessOnlyForExplicitDescriptions() {
        assertTrue(SemanticTooltipBuilder.buildBlockTooltip(block, FreshnessStatus.STALE).contains("Potentially outdated"))
        assertTrue(SemanticTooltipBuilder.buildBlockTooltip(block, FreshnessStatus.FRESH).contains("up to date"))
        val unannotated = block.copy(hasExplicitDescription = false)
        assertFalse(SemanticTooltipBuilder.buildBlockTooltip(unannotated, FreshnessStatus.FRESH).contains("up to date"))
    }

    @Test
    fun escapesAnnotationsAndPrefersTheirFullText() {
        val annotated = block.copy(badges = listOf("@Query"), rawAnnotations = listOf("@Query(\"a < b\")"))
        assertTrue(
            SemanticTooltipBuilder.buildBlockTooltip(annotated, FreshnessStatus.UNKNOWN)
                .contains("<code>@Query(&quot;a &lt; b&quot;)</code>"),
        )
        assertEquals("<html><code>a&lt;b</code><br/><code>c</code></html>", SemanticTooltipBuilder.buildAnnotationTooltip(listOf("a<b", "c")))
    }
}
