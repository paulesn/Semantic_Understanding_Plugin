package com.semanticunderstanding.core.ui

import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.freshness.FreshnessStatus
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import java.awt.Point
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage

/** Paints cards offscreen and inspects the resulting pixels and hit areas. */
class SemanticCardPaintTest : BasePlatformTestCase() {

    private val documented = SemanticBlock(
        startLine = 1,
        endLine = 4,
        summary = "Loads the configuration.",
        description = "Falls back to built-in defaults.\nLogs every override.",
        kind = SemanticBlockKind.FUNCTION,
        depth = 0,
        header = "bool Config::load(const Path& path)",
        symbolName = "load",
        freshness = FreshnessStatus.FRESH,
    )
    private val unannotated = documented.copy(
        summary = "load(...)",
        description = "",
        hasExplicitDescription = false,
        freshness = FreshnessStatus.UNKNOWN,
    )
    private val inherited = documented.copy(
        hasExplicitDescription = false,
        externalDescriptionSource = "config.hpp",
        freshness = FreshnessStatus.UNKNOWN,
    )

    override fun setUp() {
        super.setUp()
        myFixture.configureByText("sample.txt", "import os\n    load(\n        path\n    )\n    done\nend\n")
    }

    override fun tearDown() {
        try {
            SemanticUnderstandingSettings.getInstance().maxCardSummaryLines = 1
        } finally {
            super.tearDown()
        }
    }

    fun testDocumentedCardOffersEditingAndItsFreshness() {
        val card = paint(documented)
        assertEquals(setOf(CardControl.DRAG_HANDLE, CardControl.FRESHNESS_DOT, CardControl.EDIT), card.controls)
        assertEquals("Edit description", card.renderer.controlTooltip(CardControl.EDIT))
        assertEquals("Description up to date", card.renderer.controlTooltip(CardControl.FRESHNESS_DOT))
    }

    fun testUnannotatedCardOffersWritingAndGeneratingADescription() {
        for (block in listOf(unannotated, unannotated.copy(header = null, kind = SemanticBlockKind.CONTROL_FLOW))) {
            val card = paint(block)
            assertEquals(setOf(CardControl.DRAG_HANDLE, CardControl.EDIT, CardControl.GENERATE), card.controls)
            assertEquals("Add description yourself", card.renderer.controlTooltip(CardControl.EDIT))
            assertEquals("Generate description with AI", card.renderer.controlTooltip(CardControl.GENERATE))
        }
    }

    fun testAiButtonAsksForAModelUntilOneIsConfigured() {
        val configured = paint(unannotated)
        val unconfigured = paint(unannotated, isModelConfigured = false)
        assertTrue(unconfigured.renderer.controlTooltip(CardControl.GENERATE).startsWith("Add model here"))
        // Icons are not rendered in tests, so compare them instead of the pixels
        assertFalse(configured.renderer.generateIcon() == unconfigured.renderer.generateIcon())
    }

    fun testInheritedDescriptionNamesItsSourceAndStillOffersActions() {
        val card = paint(inherited)
        assertEquals(setOf(CardControl.DRAG_HANDLE, CardControl.EDIT, CardControl.GENERATE), card.controls)
        assertEquals("Add description yourself", card.renderer.controlTooltip(CardControl.EDIT))
        assertDiffers("The source must be visible", card, paint(inherited.copy(externalDescriptionSource = "other.hpp")))
        assertDiffers("The description replaces the placeholder", card, paint(unannotated))
        paint(inherited.copy(header = null, kind = SemanticBlockKind.CONTROL_FLOW))
    }

    fun testDescriptionsUseTheConfiguredNumberOfLines() {
        val singleLine = paint(inherited).image.height
        SemanticUnderstandingSettings.getInstance().maxCardSummaryLines = 3
        val lineHeight = myFixture.editor.lineHeight
        assertEquals(singleLine + 2 * lineHeight, paint(inherited).image.height)
        assertEquals(singleLine + 2 * lineHeight, paint(documented).image.height)
        assertEquals("A placeholder never wraps", singleLine, paint(unannotated).image.height)
    }

    fun testDetailsAreReservedForTheHoverPopup() {
        val plain = paint(documented)
        val detailed = paint(documented.copy(details = listOf("Manages: file")))
        assertEquals(pixels(plain.image), pixels(detailed.image))
    }

    /** @property controls Controls that can actually be hit at their center. */
    private class PaintedCard(
        val renderer: SemanticCardFoldRenderer,
        val image: BufferedImage,
        val controls: Set<CardControl>,
    )

    private fun paint(block: SemanticBlock, isModelConfigured: Boolean = true): PaintedCard {
        val editor = myFixture.editor
        val renderer = SemanticCardFoldRenderer(block, { isModelConfigured })
        lateinit var region: CustomFoldRegion
        editor.foldingModel.runBatchFoldingOperation {
            editor.foldingModel.allFoldRegions.forEach { editor.foldingModel.removeFoldRegion(it) }
            region = editor.foldingModel.addCustomLinesFolding(block.startLine, block.endLine, renderer)!!
        }
        val image = BufferedImage(region.widthInPixels, region.heightInPixels, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        try {
            val bounds = Rectangle2D.Double(0.0, 0.0, image.width.toDouble(), image.height.toDouble())
            renderer.paint(region, graphics, bounds, TextAttributes())
        } finally {
            graphics.dispose()
        }
        val controls = CardControl.entries.filterTo(mutableSetOf()) { control ->
            val anchor = renderer.controlAnchor(region, control) ?: return@filterTo false
            renderer.findControlAt(region, Point(anchor.x, anchor.y + 6)) == control
        }
        return PaintedCard(renderer, image, controls)
    }

    private fun assertDiffers(message: String, first: PaintedCard, second: PaintedCard) {
        assertFalse(message, pixels(first.image) == pixels(second.image))
    }

    private fun pixels(image: BufferedImage): List<Int> =
        image.getRGB(0, 0, image.width, image.height, null, 0, image.width).toList()
}
