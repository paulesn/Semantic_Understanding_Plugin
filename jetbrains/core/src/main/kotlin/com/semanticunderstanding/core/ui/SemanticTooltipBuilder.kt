package com.semanticunderstanding.core.ui

import com.intellij.openapi.util.text.StringUtil
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.freshness.FreshnessStatus

/**
 * Builds the HTML shown in hover popups of collapsed semantic cards.
 */
object SemanticTooltipBuilder {

    /**
     * Popup for the card itself: kind and summary, position, annotations, freshness, facts, and the full
     * description.
     *
     * @param startLine 0-based line the block starts on now, which may differ from when it was extracted.
     */
    fun buildBlockTooltip(block: SemanticBlock, freshness: FreshnessStatus, startLine: Int = block.startLine): String {
        val rows = buildList {
            add("<b>[${escape(block.kind.label)}] ${escape(block.summary)}</b>")
            add(gray("Lines ${startLine + 1}–${startLine + block.lineCount} (${block.lineCount} lines)"))
            block.externalDescriptionSource?.let { add(gray("Description from ${escape(it)}")) }
            val annotations = block.rawAnnotations.ifEmpty { block.badges }
            if (annotations.isNotEmpty()) {
                add("<span style='color:#6B8EC4;'><code>${annotations.joinToString("  ", transform = ::escape)}</code></span>")
            }
            freshnessNote(block, freshness)?.let(::add)
            block.details.forEach { add(escape(it)) }
        }
        val description = if (block.description.isNotBlank()) {
            "<br/><br/>" + escape(block.description).replace("\n", "<br/>")
        } else {
            ""
        }
        return "<html>${rows.joinToString("<br/>")}$description</html>"
    }

    /** Popup for an annotation icon: the full source of every annotation it stands for. */
    fun buildAnnotationTooltip(annotations: List<String>): String =
        "<html>${annotations.joinToString("<br/>") { "<code>${escape(it)}</code>" }}</html>"

    /** Popup for a control on the card. */
    fun buildControlTooltip(text: String): String = "<html>${escape(text)}</html>"

    private fun freshnessNote(block: SemanticBlock, freshness: FreshnessStatus): String? = when {
        !block.hasExplicitDescription -> null
        freshness == FreshnessStatus.STALE ->
            "<span style='color:#E08B12;'><b>Potentially outdated</b> — click the amber dot to mark as accurate, right-click to show the changes</span>"
        freshness == FreshnessStatus.FRESH ->
            "<span style='color:#2EA043;'>Description up to date</span>"
        else -> null
    }

    private fun gray(html: String): String = "<span style='color:gray;'>$html</span>"

    private fun escape(text: String): String = StringUtil.escapeXmlEntities(text)
}
