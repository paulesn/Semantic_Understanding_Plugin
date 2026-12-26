package com.semanticunderstanding.testing

import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.EditorGutterComponentEx
import com.intellij.openapi.extensions.ExtensionPoint
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.editor.BlockExtraction
import com.semanticunderstanding.core.editor.FoldStatePersistenceService
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer
import org.junit.Assert.assertEquals
import java.nio.file.Files

/**
 * Clicks the arrows in the gutter of an editor that has the IDE's own folds of a language, too.
 *
 * There is only one arrow per line, that of the shortest fold starting or ending there. The IDE's folds often end somewhere
 * else than the block starting on the same line, so this cannot be tested without them.
 */
class FoldArrows(
    private val fixture: CodeInsightTestFixture,
    private val support: SemanticLanguageSupport,
    private val parentDisposable: Disposable,
) {
    private val editor get() = fixture.editor as EditorEx
    private lateinit var controller: SemanticFoldingController

    init {
        val area = ApplicationManager.getApplication().extensionArea
        if (!area.hasExtensionPoint(SemanticLanguageRegistry.EP_NAME)) {
            area.registerExtensionPoint(
                SemanticLanguageRegistry.EP_NAME.name,
                SemanticLanguageSupport::class.java.name,
                ExtensionPoint.Kind.INTERFACE,
                true,
            )
        }
        SemanticLanguageRegistry.EP_NAME.point.registerExtension(support, parentDisposable)
    }

    /**
     * Opens a file like the IDE does, including the folds it collapses on its own if it [hasFolds] already.
     *
     * @param saved Which blocks were collapsed when the file was closed.
     */
    fun open(
        fileName: String,
        text: String,
        saved: FoldStatePersistenceService.State = FoldStatePersistenceService.State(),
        hasFolds: Boolean = true,
    ) {
        fixture.configureByText(fileName, text)
        // The fixture uses the same editor for all files
        editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)?.let(Disposer::dispose)
        FoldStatePersistenceService.getInstance(fixture.project).loadState(saved)
        editor.foldingModel.runBatchFoldingOperation {
            editor.foldingModel.allFoldRegions.forEach { editor.foldingModel.removeFoldRegion(it) }
        }
        controller = SemanticFoldingController(editor)
        Disposer.register(parentDisposable, controller)
        editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, controller)
        controller.install()
        if (hasFolds) createFolds()
        controller.syncFolding()
    }

    /** Lets the IDE create its folds, which it does some time after a file was opened, or adapt them [afterEdit]s. */
    fun createFolds(afterEdit: Boolean = false) {
        val foldingManager = CodeFoldingManager.getInstance(fixture.project)
        val updating = ApplicationManager.getApplication().executeOnPooledThread<Runnable?> {
            ReadAction.compute<Runnable?, RuntimeException> { foldingManager.updateFoldRegionsAsync(editor, !afterEdit) }
        }
        PlatformTestUtil.waitForFuture(updating)?.run()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    /** Refreshes the cards at once after an edit. */
    fun sync() {
        controller.syncFolding()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    fun expandAll() {
        controller.expandAll()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    /** Shows only the code that differs from the [former] text and returns the message for the user. */
    fun collapseUnchanged(former: String): String {
        val version = checkNotNull(BlockExtraction.Copy.of(fixture.file, support, former)).version()
        return controller.collapseUnchanged(version, "yesterday").also { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }
    }

    /** See [SemanticFoldingController.restoreFormerCards]. */
    fun restoreFormerCards(): Boolean = controller.restoreFormerCards()

    /** Clicks the arrow of a fold starting on the 0-based [line]. Returns `false` if there is none. */
    fun click(line: Int): Boolean {
        val fold = foldAt(line)?.takeIf { it.startLine == line } ?: return false
        editor.foldingModel.runBatchFoldingOperation { fold.isExpanded = !fold.isExpanded }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        return true
    }

    /** The 0-based first and last lines of all cards. */
    fun cards(): List<IntRange> = editor.foldingModel.allFoldRegions.filterIsInstance<CustomFoldRegion>()
        .filter { it.isValid && it.renderer is SemanticCardFoldRenderer }
        .map { it.startLine..editor.document.getLineNumber(it.endOffset) }

    /** Placeholders of the collapsed folds that are not cards. */
    fun collapsedFolds(): List<String> = foldsOfTheIde().map { it.placeholderText }

    /** The 0-based first and last lines of the collapsed folds that are not cards. */
    fun collapsedFoldLines(): List<IntRange> = foldsOfTheIde()
        .map { editor.document.getLineNumber(it.startOffset)..editor.document.getLineNumber(it.endOffset) }

    private fun foldsOfTheIde(): List<FoldRegion> = editor.foldingModel.allFoldRegions.filter { it !is CustomFoldRegion && !it.isExpanded }

    /**
     * Clicks each arrow in the golden sources of [language] and asserts that it leads to a card for every block, except for
     * those that share their first line with another one. Behind the bracket closing a preceding block, as in `} else {`,
     * the only arrow may be the one marking the end of that block.
     *
     * @param unreachable Blocks without an arrow, as `file.ext:line`.
     */
    fun assertCollapseEachBlock(language: String, unreachable: Set<String> = emptySet()) {
        val missing = ParityFixtures.sources(language).flatMap { source ->
            val fileName = source.fileName.toString()
            val text = Files.readString(source)
            open(fileName, text)
            expandAll()
            val lines = text.lines()
            val firstLines = lines.indices.flatMapTo(mutableSetOf()) { line -> firstLinesOfCardsAfterClick(line) }
            blocks()
                .filter { it.startLine < it.endLine && it.startLine !in firstLines && lines[it.startLine].trim().first() !in "}])" }
                .filterNot { block ->
                    // The clicks before may have replaced a fold of the IDE that was in the way of a card
                    (block.startLine..block.endLine).any {
                        open(fileName, text)
                        expandAll()
                        block.startLine in firstLinesOfCardsAfterClick(it)
                    }
                }
                .map { "$fileName:${it.startLine + 1}" }
        }
        assertEquals("Blocks that cannot be collapsed by their arrow", unreachable, missing.toSet())
    }

    private fun firstLinesOfCardsAfterClick(line: Int): List<Int> =
        if (click(line)) cards().map { it.first }.also { expandAll() } else emptyList()

    private fun blocks(): List<SemanticBlock> {
        val document = editor.document
        return SemanticBlockMerger.mergeBlocks(
            virtualBlocks = SemanticBlockParser.parse(document.charsSequence, includeRegions = true, commentSyntax = support.commentSyntax),
            psiBlocks = support.extractPsiBlocks(fixture.file, document),
        )
    }

    private fun foldAt(line: Int): FoldRegion? {
        val gutter = editor.gutter as EditorGutterComponentEx
        val y = editor.logicalPositionToXY(LogicalPosition(line, 0)).y + editor.lineHeight / 2
        return (0 until gutter.width.coerceAtLeast(MIN_GUTTER_WIDTH)).firstNotNullOfOrNull { gutter.findFoldingAnchorAt(it, y) }
    }

    private val FoldRegion.startLine: Int get() = editor.document.getLineNumber(startOffset)

    private companion object {
        /** The gutter is not laid out in tests. */
        const val MIN_GUTTER_WIDTH = 200
    }
}
