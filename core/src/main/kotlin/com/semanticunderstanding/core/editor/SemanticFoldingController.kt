package com.semanticunderstanding.core.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.editor.ex.FoldingModelEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.Alarm
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import com.semanticunderstanding.core.split.SplitCommentController
import com.semanticunderstanding.core.ui.SemanticBlockHoverListener
import com.semanticunderstanding.core.ui.SemanticCardClickListener
import com.semanticunderstanding.core.ui.SemanticCardDragHandler
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer

/**
 * Manages virtual (`@step`, `region`) and language PSI semantic blocks on a single [Editor].
 *
 * Because IntelliJ [CustomFoldRegion]s are always collapsed (`shouldNeverExpand = true`):
 * - **Expanded state:** No [CustomFoldRegion] is installed. Standard language folds (or expanded
 *   virtual-block [FoldRegion]s) provide normal gutter `-` controls.
 * - **Collapsed state:** Collapsing a matching standard fold (via gutter `-` / `Ctrl+-`) or
 *   clicking **Collapse All** replaces it with a [CustomFoldRegion] rendered by
 *   [SemanticCardFoldRenderer].
 * - **Expanding a card:** Removes the [CustomFoldRegion] (via card click, gutter expand icon,
 *   `+ Add yourself`, or **Expand All**), restoring the full code and gutter `-` control.
 */
class SemanticFoldingController(private val editor: Editor) : Disposable {

    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, this)
    private val dragHandler = SemanticCardDragHandler(editor)
    private val hoverListener = SemanticBlockHoverListener(editor, dragHandler)
    private val clickListener = SemanticCardClickListener(editor, dragHandler)

    private var isUpdating = false
    private var hasRestoredPersistedFolds = false
    private val pendingCollapsedRegions = mutableListOf<FoldRegion>()
    private val managedVirtualFolds = mutableSetOf<FoldRegion>()

    private val documentListener = object : DocumentListener {
        override fun documentChanged(event: DocumentEvent) {
            scheduleSync()
        }
    }

    private val foldingListener = object : FoldingListener {
        override fun onFoldRegionStateChange(region: FoldRegion) {
            if (isUpdating) return
            if (region.getUserData(SplitCommentController.SPLIT_COMMENT_FOLD_KEY) == true) return
            if (region !is CustomFoldRegion && region.isValid && !region.isExpanded) {
                pendingCollapsedRegions.add(region)
            }
        }

        override fun onFoldProcessingEnd() {
            if (isUpdating || pendingCollapsedRegions.isEmpty()) return
            val toConvert = pendingCollapsedRegions.toList()
            pendingCollapsedRegions.clear()
            ApplicationManager.getApplication().invokeLater {
                if (!editor.isDisposed) {
                    convertCollapsedFoldsToCards(toConvert)
                }
            }
        }
    }

    /**
     * Attaches listeners to [editor] and synchronizes virtual fold handles (restoring any
     * previously persisted collapsed semantic cards for this file).
     */
    fun install() {
        editor.addEditorMouseMotionListener(hoverListener, this)
        editor.addEditorMouseListener(clickListener, this)
        editor.document.addDocumentListener(documentListener, this)
        (editor.foldingModel as? FoldingModelEx)?.addListener(foldingListener, this)
        scheduleSync(delayMs = 150)
    }

    private fun scheduleSync(delayMs: Int = 250) {
        alarm.cancelAllRequests()
        alarm.addRequest({
            if (!editor.isDisposed) {
                syncFolding()
            }
        }, delayMs)
    }

    /**
     * Refreshes virtual fold handles (restoring persisted collapsed cards on first sync)
     * and updates any currently collapsed cards after edits.
     */
    fun syncFolding() {
        val blocks = extractAllBlocks()
        val foldingModel = editor.foldingModel

        withBatchUpdate {
            val activeCards = foldingModel.allFoldRegions
                .filterIsInstance<CustomFoldRegion>()
                .filter { it.renderer is SemanticCardFoldRenderer }

            val collapsedRanges = activeCards.mapTo(mutableSetOf()) { region ->
                val b = (region.renderer as SemanticCardFoldRenderer).block
                b.startLine to b.endLine
            }

            if (!hasRestoredPersistedFolds && blocks.isNotEmpty()) {
                hasRestoredPersistedFolds = true
                val restored = loadPersistedCollapsedRanges(blocks)
                if (restored.isNotEmpty()) {
                    collapsedRanges.addAll(restored)
                }
            }

            // Refresh currently collapsed cards so edited summaries/descriptions update live
            activeCards.forEach { foldingModel.removeFoldRegion(it) }
            for (block in blocks) {
                if ((block.startLine to block.endLine) in collapsedRanges) {
                    addCardRegion(block)
                }
            }

            syncVirtualFoldHandles(blocks, collapsedRanges)
        }
    }

    /**
     * Collapses all semantic blocks (virtual and language PSI) into their colored summary cards.
     */
    fun collapseAll() {
        val blocks = extractAllBlocks()
        val foldingModel = editor.foldingModel
        hasRestoredPersistedFolds = true

        withBatchUpdate {
            // Clear existing custom cards and virtual fold handles
            foldingModel.allFoldRegions
                .filterIsInstance<CustomFoldRegion>()
                .filter { it.renderer is SemanticCardFoldRenderer }
                .forEach { foldingModel.removeFoldRegion(it) }

            clearVirtualFoldHandles()

            // Expand underlying standard folds so they don't stay collapsed when cards are later expanded
            foldingModel.allFoldRegions
                .filter {
                    it !is CustomFoldRegion &&
                        !it.isExpanded &&
                        it.getUserData(SplitCommentController.SPLIT_COMMENT_FOLD_KEY) != true
                }
                .forEach { it.isExpanded = true }

            for (block in blocks) {
                addCardRegion(block)
            }
        }
        persistCurrentCollapsedState(blocks)
    }

    /**
     * Expands all collapsed semantic cards and restores standard expanded fold handles.
     */
    fun expandAll() {
        val blocks = extractAllBlocks()
        val foldingModel = editor.foldingModel
        hasRestoredPersistedFolds = true

        withBatchUpdate {
            foldingModel.allFoldRegions
                .filterIsInstance<CustomFoldRegion>()
                .filter { it.renderer is SemanticCardFoldRenderer }
                .forEach { foldingModel.removeFoldRegion(it) }

            foldingModel.allFoldRegions
                .filter {
                    it !is CustomFoldRegion &&
                        !it.isExpanded &&
                        it.getUserData(SplitCommentController.SPLIT_COMMENT_FOLD_KEY) != true
                }
                .forEach { it.isExpanded = true }

            syncVirtualFoldHandles(blocks, collapsedRanges = emptySet())
        }
        persistCollapsedRanges(blocks, emptySet())
    }

    /**
     * Expands a single collapsed [CustomFoldRegion] card by removing it from the folding model.
     */
    fun expandRegion(region: CustomFoldRegion) {
        if (!region.isValid) return
        val block = (region.renderer as? SemanticCardFoldRenderer)?.block
        withBatchUpdate {
            editor.foldingModel.removeFoldRegion(region)
            if (block != null && (isVirtualKind(block.kind) || !hasExistingFoldHandleFor(block))) {
                addVirtualFoldHandle(block)
            }
        }
        persistCurrentCollapsedState()
    }

    private fun convertCollapsedFoldsToCards(regions: List<FoldRegion>) {
        val document = editor.document
        if (document.lineCount == 0) return
        val blocks = extractAllBlocks()
        if (blocks.isEmpty()) return

        var convertedAny = false
        withBatchUpdate {
            for (stdRegion in regions) {
                if (!stdRegion.isValid || stdRegion.isExpanded) continue
                val startLine = document.getLineNumber(stdRegion.startOffset)
                val endLine = document.getLineNumber(
                    (stdRegion.endOffset - 1).coerceAtLeast(stdRegion.startOffset)
                )
                val matched = matchBlockForFold(blocks, startLine, endLine) ?: continue

                if (stdRegion in managedVirtualFolds) {
                    managedVirtualFolds.remove(stdRegion)
                    editor.foldingModel.removeFoldRegion(stdRegion)
                } else {
                    val cardStart = document.getLineStartOffset(matched.startLine)
                    val cardEnd = document.getLineEndOffset(matched.endLine)
                    if (stdRegion.startOffset == cardStart && stdRegion.endOffset == cardEnd) {
                        editor.foldingModel.removeFoldRegion(stdRegion)
                    } else {
                        // Keep the IDE's nested { ... } fold expanded underneath the card
                        stdRegion.isExpanded = true
                    }
                }

                addCardRegion(matched)
                convertedAny = true
            }
        }
        if (convertedAny) {
            persistCurrentCollapsedState(blocks)
        }
    }

    private fun addCardRegion(block: SemanticBlock): CustomFoldRegion? {
        val document = editor.document
        val lineCount = document.lineCount
        if (block.startLine !in 0 until lineCount || block.endLine !in block.startLine until lineCount) {
            return null
        }
        val cardStart = document.getLineStartOffset(block.startLine)
        val cardEnd = document.getLineEndOffset(block.endLine)

        // Remove any non-custom FoldRegion with exact identical line-start..line-end bounds
        // (such as built-in region folds) that would block addCustomLinesFolding.
        editor.foldingModel.allFoldRegions
            .filter { it !is CustomFoldRegion && it.startOffset == cardStart && it.endOffset == cardEnd }
            .forEach { editor.foldingModel.removeFoldRegion(it) }

        val renderer = SemanticCardFoldRenderer(block) { region ->
            if (!editor.isDisposed) {
                expandRegion(region)
            }
        }
        return editor.foldingModel.addCustomLinesFolding(block.startLine, block.endLine, renderer)
    }

    private fun syncVirtualFoldHandles(blocks: List<SemanticBlock>, collapsedRanges: Set<Pair<Int, Int>>) {
        clearVirtualFoldHandles()
        for (block in blocks) {
            if ((block.startLine to block.endLine) in collapsedRanges) continue
            if (isVirtualKind(block.kind) || !hasExistingFoldHandleFor(block)) {
                addVirtualFoldHandle(block)
            }
        }
    }

    private fun hasExistingFoldHandleFor(block: SemanticBlock): Boolean {
        val document = editor.document
        if (document.lineCount == 0) return false
        return editor.foldingModel.allFoldRegions.any { region ->
            if (!region.isValid || region is CustomFoldRegion) return@any false
            if (region.getUserData(SplitCommentController.SPLIT_COMMENT_FOLD_KEY) == true) return@any false
            val rStart = document.getLineNumber(region.startOffset)
            val rEnd = document.getLineNumber((region.endOffset - 1).coerceAtLeast(region.startOffset))
            rEnd == block.endLine && rStart in block.startLine..block.endLine
        }
    }

    private fun addVirtualFoldHandle(block: SemanticBlock) {
        val document = editor.document
        if (block.startLine !in 0 until document.lineCount || block.endLine !in (block.startLine + 1) until document.lineCount) {
            return
        }
        val startOffset = document.getLineStartOffset(block.startLine)
        val endOffset = document.getLineEndOffset(block.endLine)
        val alreadyExists = editor.foldingModel.allFoldRegions.any {
            it.isValid && it.startOffset == startOffset && it.endOffset == endOffset
        }
        if (alreadyExists) return

        val fold = editor.foldingModel.addFoldRegion(startOffset, endOffset, block.summary)
        if (fold != null) {
            fold.isExpanded = true
            managedVirtualFolds.add(fold)
        }
    }

    private fun clearVirtualFoldHandles() {
        managedVirtualFolds.filter { it.isValid }.forEach { editor.foldingModel.removeFoldRegion(it) }
        managedVirtualFolds.clear()
    }

    /**
     * Collapses the semantic block matching [startLine]..[endLine] into its summary card.
     * When [markFresh] is `true`, records the current normalized body hash as verified in
     * [com.semanticunderstanding.core.freshness.SemanticHashStore].
     */
    fun collapseRange(startLine: Int, endLine: Int, markFresh: Boolean = false) {
        val blocks = extractAllBlocks()
        val matched = matchBlockForFold(blocks, startLine, endLine) ?: return
        val effectiveBlock = if (markFresh && matched.hasExplicitDescription) {
            val project = editor.project
            val commentSyntax = SemanticLanguageRegistry.forEditor(editor)?.commentSyntax ?: CommentSyntax.C_STYLE
            if (project != null && !project.isDisposed) {
                com.semanticunderstanding.core.freshness.SemanticFreshnessEvaluator.markBlockFresh(
                    project = project,
                    editor = editor,
                    targetBlock = matched,
                    allBlocks = blocks,
                    commentSyntax = commentSyntax,
                )
            }
            matched.copy(freshness = com.semanticunderstanding.core.freshness.FreshnessStatus.FRESH)
        } else {
            matched
        }
        withBatchUpdate {
            addCardRegion(effectiveBlock)
        }
        persistCurrentCollapsedState(blocks)
    }

    /**
     * Marks the collapsed card [region] as accurate in [com.semanticunderstanding.core.freshness.SemanticHashStore]
     * and immediately switches its left status dot to green without expanding the card.
     */
    fun markBlockAccurate(region: CustomFoldRegion) {
        if (!region.isValid) return
        val renderer = region.renderer as? SemanticCardFoldRenderer ?: return
        val project = editor.project ?: return
        if (project.isDisposed) return

        val blocks = extractAllBlocks()
        val commentSyntax = SemanticLanguageRegistry.forEditor(editor)?.commentSyntax ?: CommentSyntax.C_STYLE
        com.semanticunderstanding.core.freshness.SemanticFreshnessEvaluator.markBlockFresh(
            project = project,
            editor = editor,
            targetBlock = renderer.block,
            allBlocks = blocks,
            commentSyntax = commentSyntax,
        )
        renderer.freshnessOverride = com.semanticunderstanding.core.freshness.FreshnessStatus.FRESH
        region.repaint()
    }

    private fun extractAllBlocks(): List<SemanticBlock> {
        val document = editor.document
        val lineCount = document.lineCount
        if (lineCount == 0) return emptyList()

        val languageSupport = SemanticLanguageRegistry.forEditor(editor)
        val commentSyntax = languageSupport?.commentSyntax ?: CommentSyntax.C_STYLE
        val includeRegions = SemanticUnderstandingSettings.getInstance().includeRegions
        val virtualBlocks = SemanticBlockParser.parse(
            text = document.charsSequence,
            includeRegions = includeRegions,
            commentSyntax = commentSyntax,
        )

        val project = editor.project
        val psiFile = if (project != null && !project.isDisposed) {
            val psiDocManager = PsiDocumentManager.getInstance(project)
            if (psiDocManager.isUncommited(document)) {
                psiDocManager.commitDocument(document)
            }
            psiDocManager.getPsiFile(document)
        } else {
            null
        }
        val psiBlocks = if (psiFile != null && languageSupport != null) {
            languageSupport.extractPsiBlocks(psiFile, document)
        } else {
            emptyList()
        }

        val merged = SemanticBlockMerger.mergeBlocks(virtualBlocks, psiBlocks)
            .filter { it.startLine in 0 until lineCount && it.endLine in (it.startLine + 1) until lineCount }

        return com.semanticunderstanding.core.freshness.SemanticFreshnessEvaluator.annotateBlocks(
            project = project,
            editor = editor,
            blocks = merged,
            commentSyntax = commentSyntax,
            onAsyncBlameReady = {
                if (!editor.isDisposed) {
                    syncFolding()
                }
            },
        )
    }

    private inline fun withBatchUpdate(crossinline action: () -> Unit) {
        isUpdating = true
        try {
            editor.foldingModel.runBatchFoldingOperation {
                action()
            }
        } finally {
            isUpdating = false
        }
    }

    private fun isVirtualKind(kind: SemanticBlockKind): Boolean = when (kind) {
        SemanticBlockKind.STEP,
        SemanticBlockKind.VALIDATION,
        SemanticBlockKind.IO,
        SemanticBlockKind.ERROR,
        SemanticBlockKind.TRANSFORM,
        SemanticBlockKind.REGION,
        -> true
        else -> false
    }

    /**
     * Re-extracts blocks after a drag-and-drop reorder and collapses all blocks matching
     * [collapsedRanges] while refreshing virtual fold handles.
     */
    fun applyCollapsedRanges(collapsedRanges: Set<Pair<Int, Int>>) {
        val blocks = extractAllBlocks()
        val foldingModel = editor.foldingModel
        hasRestoredPersistedFolds = true

        withBatchUpdate {
            foldingModel.allFoldRegions
                .filterIsInstance<CustomFoldRegion>()
                .filter { it.renderer is SemanticCardFoldRenderer }
                .forEach { foldingModel.removeFoldRegion(it) }

            for (block in blocks) {
                if ((block.startLine to block.endLine) in collapsedRanges) {
                    addCardRegion(block)
                }
            }
            syncVirtualFoldHandles(blocks, collapsedRanges)
        }
        persistCurrentCollapsedState(blocks)
    }

    private fun loadPersistedCollapsedRanges(blocks: List<SemanticBlock>): Set<Pair<Int, Int>> {
        val project = editor.project ?: return emptySet()
        if (project.isDisposed) return emptySet()
        val fileKey = FoldStatePersistenceService.resolveFileKey(project, editor) ?: return emptySet()
        val savedKeys = FoldStatePersistenceService.getInstance(project).getCollapsedKeys(fileKey)
        return FoldStatePersistenceService.resolveCollapsedRanges(fileKey, blocks, savedKeys)
    }

    private fun persistCurrentCollapsedState(preExtractedBlocks: List<SemanticBlock>? = null) {
        if (editor.isDisposed) return
        val blocks = preExtractedBlocks ?: extractAllBlocks()
        val collapsedRanges = editor.foldingModel.allFoldRegions
            .filterIsInstance<CustomFoldRegion>()
            .filter { it.isValid && it.renderer is SemanticCardFoldRenderer }
            .mapTo(mutableSetOf()) { region ->
                val b = (region.renderer as SemanticCardFoldRenderer).block
                b.startLine to b.endLine
            }
        persistCollapsedRanges(blocks, collapsedRanges)
    }

    private fun persistCollapsedRanges(
        blocks: List<SemanticBlock>,
        collapsedRanges: Set<Pair<Int, Int>>,
    ) {
        val project = editor.project ?: return
        if (project.isDisposed) return
        val fileKey = FoldStatePersistenceService.resolveFileKey(project, editor) ?: return
        val keys = FoldStatePersistenceService.computeCollapsedKeys(fileKey, blocks, collapsedRanges)
        FoldStatePersistenceService.getInstance(project).setCollapsedKeys(fileKey, keys)
    }

    override fun dispose() {
        Disposer.dispose(dragHandler)
        Disposer.dispose(alarm)
    }

    companion object {
        val CONTROLLER_KEY: Key<SemanticFoldingController> =
            Key.create("semantic.understanding.folding.controller")

        /**
         * Returns `true` if [editor] is backed by a file handled by any registered language module.
         */
        fun isSupportedEditor(editor: Editor): Boolean = SemanticLanguageRegistry.isSupportedEditor(editor)

        /**
         * Matches a collapsed standard fold region spanning [foldStartLine]..[foldEndLine]
         * to the narrowest enclosing [SemanticBlock] ending on [foldEndLine].
         */
        fun matchBlockForFold(
            blocks: List<SemanticBlock>,
            foldStartLine: Int,
            foldEndLine: Int,
        ): SemanticBlock? {
            val exact = blocks.firstOrNull { it.startLine == foldStartLine && it.endLine == foldEndLine }
            if (exact != null) return exact

            return blocks
                .filter { it.endLine == foldEndLine && foldStartLine in it.startLine..it.endLine }
                .maxByOrNull { it.startLine }
        }

        /**
         * Collapses all semantic blocks in [editor] into their summary cards.
         */
        fun collapseAll(editor: Editor) {
            val controller = editor.getUserData(CONTROLLER_KEY)
            if (controller != null) {
                controller.collapseAll()
                return
            }
            if (!isSupportedEditor(editor)) return
            val fallback = SemanticFoldingController(editor)
            editor.putUserData(CONTROLLER_KEY, fallback)
            fallback.install()
            fallback.collapseAll()
        }

        /**
         * Expands all collapsed semantic cards in [editor].
         */
        fun expandAll(editor: Editor) {
            val controller = editor.getUserData(CONTROLLER_KEY)
            if (controller != null) {
                controller.expandAll()
                return
            }
            editor.foldingModel.runBatchFoldingOperation {
                editor.foldingModel.allFoldRegions
                    .filterIsInstance<CustomFoldRegion>()
                    .filter { it.renderer is SemanticCardFoldRenderer }
                    .forEach { editor.foldingModel.removeFoldRegion(it) }
            }
        }

        /**
         * Expands a single collapsed semantic card [region] in [editor].
         */
        fun expandRegion(editor: Editor, region: CustomFoldRegion) {
            val controller = editor.getUserData(CONTROLLER_KEY)
            if (controller != null) {
                controller.expandRegion(region)
                return
            }
            editor.foldingModel.runBatchFoldingOperation {
                if (region.isValid) {
                    editor.foldingModel.removeFoldRegion(region)
                }
            }
        }

        /**
         * Collapses the semantic block matching [startLine]..[endLine] in [editor] into its card.
         */
        fun collapseRange(editor: Editor, startLine: Int, endLine: Int, markFresh: Boolean = false) {
            val controller = editor.getUserData(CONTROLLER_KEY) ?: return
            controller.collapseRange(startLine, endLine, markFresh = markFresh)
        }

        /**
         * Marks a collapsed semantic card [region] as accurate and turns its status dot green.
         */
        fun markBlockAccurate(editor: Editor, region: CustomFoldRegion) {
            val controller = editor.getUserData(CONTROLLER_KEY) ?: return
            controller.markBlockAccurate(region)
        }

        /**
         * Re-collapses semantic cards matching [collapsedRanges] in [editor] after a block reorder.
         */
        fun applyCollapsedRanges(editor: Editor, collapsedRanges: Set<Pair<Int, Int>>) {
            val controller = editor.getUserData(CONTROLLER_KEY) ?: return
            controller.applyCollapsedRanges(collapsedRanges)
        }

        /**
         * Refreshes currently collapsed semantic cards in [editor] (recalculating heights and
         * visuals after a settings change such as max card comment lines).
         */
        fun refreshCollapsedCards(editor: Editor) {
            if (editor.isDisposed) return
            val controller = editor.getUserData(CONTROLLER_KEY) ?: return
            controller.syncFolding()
        }
    }
}
