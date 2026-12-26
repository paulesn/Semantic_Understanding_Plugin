package com.semanticunderstanding.core.editor

import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionResult
import com.intellij.openapi.actionSystem.ex.AnActionListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.actionSystem.EditorAction
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.editor.ex.FoldingModelEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.changes.ChangedBlocks
import com.semanticunderstanding.core.changes.TextVersion
import com.semanticunderstanding.core.freshness.BlockContentHasher
import com.semanticunderstanding.core.freshness.FreshnessStatus
import com.semanticunderstanding.core.freshness.SemanticFreshnessService
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.split.SplitCommentController
import com.semanticunderstanding.core.ui.ModelAvailability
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
 *   `+ Add yourself`, or **Expand All**), restoring the full code and gutter `-` control. Navigating to code inside of
 *   it (see [revealCaret]) and keys about to change that code (see [CardGuard]) do the same.
 */
class SemanticFoldingController(private val editor: Editor) : Disposable {

    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, this)
    private val dragHandler = SemanticCardDragHandler(editor)
    private val hoverListener = SemanticBlockHoverListener(editor, dragHandler)
    private val clickListener = SemanticCardClickListener(editor, dragHandler)

    private var isUpdating = false
    private var hasRestoredPersistedFolds = false

    /** Folds to be turned into cards, and whether the user collapsed them, as opposed to the IDE creating them collapsed. */
    private val pendingCollapsedRegions = mutableMapOf<FoldRegion, Boolean>()

    /** Folds created or expanded in the current folding operation. */
    private val newlyExpandedRegions = mutableSetOf<FoldRegion>()
    private val managedVirtualFolds = mutableSetOf<FoldRegion>()
    private val memory = CardMemory(editor.document)

    /** Those found by the last [syncFolding]. */
    internal val analyzedBlocks = AnalyzedBlocks(editor)

    /** The cards as they were before those of unchanged blocks were shown, until all blocks are collapsed or expanded. */
    private var formerCards: FormerCards? = null

    /** Lines with a change, which the IDE must not hide when it creates folds, until the user does. */
    private var linesToKeepOpen: List<RangeMarker> = emptyList()

    /** Whether a card leaves out a line of its block because the user is writing there. */
    private var hasIncompleteCards = false

    /** Whether [completeExpansion] is going to run in a later event. */
    private var isCompletingExpansion = false

    private val documentListener = object : DocumentListener {
        override fun documentChanged(event: DocumentEvent) {
            scheduleSync()
        }
    }

    private val foldingListener = object : FoldingListener {
        override fun onFoldRegionStateChange(region: FoldRegion) {
            if (isUpdating) return
            if (region.getUserData(SplitCommentController.SPLIT_COMMENT_FOLD_KEY) == true) return
            if (region is CustomFoldRegion || !region.isValid) return
            if (region.isExpanded) {
                newlyExpandedRegions.add(region)
            } else {
                // The IDE creates a fold first and collapses it next, for example those of one-line methods
                pendingCollapsedRegions[region] = region !in newlyExpandedRegions
            }
        }

        override fun onFoldProcessingEnd() {
            newlyExpandedRegions.clear()
            if (isUpdating || pendingCollapsedRegions.isEmpty()) return
            val toConvert = pendingCollapsedRegions.toMap()
            pendingCollapsedRegions.clear()
            ApplicationManager.getApplication().invokeLater {
                if (!editor.isDisposed) {
                    if (linesToKeepOpen.isNotEmpty()) expandLinesToKeepOpen(toConvert)
                    convertCollapsedFoldsToCards(toConvert)
                }
            }
        }
    }

    private val caretListener = object : CaretListener {
        override fun caretPositionChanged(event: CaretEvent) {
            if (hasIncompleteCards) scheduleSync()
            revealCaret(event.caret, isNew = false)
        }

        override fun caretAdded(event: CaretEvent) = revealCaret(event.caret, isNew = true)
    }

    /** Whether one of the basic actions of the editor is running, such as moving the caret by a word or duplicating a line. */
    private var isEditorActionRunning = false

    private val actionListener = object : AnActionListener {
        override fun beforeActionPerformed(action: AnAction, event: AnActionEvent) {
            // The search and others derive from the same class, but lead somewhere else
            isEditorActionRunning = action is EditorAction && ActionManager.getInstance().getId(action)?.startsWith("Editor") == true
        }

        override fun afterActionPerformed(action: AnAction, event: AnActionEvent, result: AnActionResult) {
            isEditorActionRunning = false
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
        editor.caretModel.addCaretListener(caretListener, this)
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(AnActionListener.TOPIC, actionListener)
        (editor.foldingModel as? FoldingModelEx)?.addListener(foldingListener, this)
        editor.project?.takeUnless { it.isDisposed }?.let { project ->
            SemanticFreshnessService.getInstance(project).subscribe(editor.document, this) {
                if (!editor.isDisposed) syncFolding()
            }
        }
        ModelAvailability.refresh()
        scheduleSync(delayMs = 150)
    }

    private fun scheduleSync(delayMs: Int = 250) {
        alarm.cancelAllRequests()
        alarm.addRequest({
            if (!editor.isDisposed) {
                prepareAndSync()
            }
        }, delayMs)
    }

    /** Lets the language load data from other files in the background, then refreshes folds on the UI thread. */
    private fun prepareAndSync() {
        val project = editor.project
        val language = SemanticLanguageRegistry.forEditor(editor)
        if (project == null || project.isDisposed || language == null) {
            syncFolding()
            return
        }
        val document = editor.document
        ReadAction.nonBlocking<Unit> {
            PsiDocumentManager.getInstance(project).getPsiFile(document)?.let { language.prepare(it, document) }
        }
            .withDocumentsCommitted(project)
            .expireWith(this)
            .coalesceBy(this)
            .finishOnUiThread(ModalityState.defaultModalityState()) {
                if (!editor.isDisposed) {
                    syncFolding()
                }
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /**
     * Refreshes virtual fold handles (restoring persisted collapsed cards on first sync)
     * and updates any currently collapsed cards after edits.
     */
    fun syncFolding() {
        if (dragHandler.isDragging) {
            // Replacing the dragged card would silently cancel the drag
            scheduleSync()
            return
        }
        // Once the file was renamed, its blocks may not be found until it gets a supported name again
        if (!isSupportedEditor(editor)) return
        val extracted = extractAllBlocks()
        val blocks = extracted.blocks
        val foldingModel = editor.foldingModel

        val activeCards = collapsedCards()
        val hadCards = activeCards.isNotEmpty() || !memory.isEmpty
        val blocksByKey = if (hadCards) identityKeys(blocks).zip(blocks).toMap() else emptyMap()
        withBatchUpdate {
            val previousRenderers = mutableMapOf<Pair<Int, Int>, SemanticCardFoldRenderer>()
            val missing = mutableListOf<CustomFoldRegion>()
            val incomplete = mutableMapOf<CustomFoldRegion, Pair<Int, Int>>()
            for (region in activeCards) {
                val block = blockOf(region, blocks)
                when {
                    block == null || memory.hasLostItsBlock(region, blocksByKey) -> missing.add(region)
                    isWritingNextTo(region, block) -> incomplete[region] = block.startLine to block.endLine
                    else -> previousRenderers[block.startLine to block.endLine] = region.renderer as SemanticCardFoldRenderer
                }
            }
            hasIncompleteCards = incomplete.isNotEmpty()
            val kept = incomplete.keys.toMutableSet()
            val collapsedRanges = previousRenderers.keys.toMutableSet()
            if (hadCards) {
                val changes = memory.onAnalyzed(blocksByKey, missing, ::hasSyntaxErrors)
                kept.addAll(changes.kept)
                collapsedRanges.addAll(rangesOf(blocks, changes.returned).filterNot(::holdsCaret))
            }
            // A handle collapsed by the user becomes a card in a later event. Recreating the handles below would
            // swallow that click if this refresh runs first (e.g. because `git blame` finished), so convert it here.
            val collapsedHandles = managedVirtualFolds.filter { it.isValid && !it.isExpanded }
            if (collapsedHandles.isNotEmpty()) {
                val bodies = bodyIndex()
                collapsedHandles.mapNotNullTo(collapsedRanges) { handle ->
                    val (startLine, endLine) = handle.liveLines()
                    matchBlockForFold(blocks, startLine, endLine, bodies::bodyOpenLine)?.let { it.startLine to it.endLine }
                }
            }

            if (!hasRestoredPersistedFolds && blocks.isNotEmpty()) {
                hasRestoredPersistedFolds = true
                // Whoever opened the file at a certain place wants to see it
                collapsedRanges.addAll(restorePersistedRanges(blocks).filterNot(::holdsCaret))
            }

            // Refresh currently collapsed cards so edited summaries/descriptions update live
            activeCards.filter { it !in kept }.forEach { foldingModel.removeFoldRegion(it) }
            for (block in blocks) {
                val range = block.startLine to block.endLine
                if (range in collapsedRanges) {
                    val card = addCardRegion(block)
                    previousRenderers[range]?.let { (card?.renderer as? SemanticCardFoldRenderer)?.adoptStateOf(it) }
                }
            }

            syncVirtualFoldHandles(extracted, collapsedRanges + incomplete.values)
            recordCards(blocks)
            // Edits change the keys blocks are persisted under, so keep the stored ones up to date
            if (hadCards || collapsedHandles.isNotEmpty()) persistCards()
        }
        analyzedBlocks.update(blocks, identityKeys(blocks), extracted::isCommentDelimited)
    }

    /**
     * Collapses all semantic blocks (virtual and language PSI) into their colored summary cards.
     */
    fun collapseAll() {
        val blocks = extractAllBlocks().blocks
        hasRestoredPersistedFolds = true
        formerCards = null
        keepOpen(emptySet())

        memory.forgetLost()
        withBatchUpdate {
            // Clear existing custom cards and virtual fold handles
            removeCards(blocks)
            clearVirtualFoldHandles()

            // Expand underlying standard folds so they don't stay collapsed when cards are later expanded
            expandStandardFolds()

            for (block in blocks) {
                addCardRegion(block)
            }
        }
        recordAndPersistCards(blocks)
    }

    /**
     * Expands all collapsed semantic cards and restores standard expanded fold handles.
     */
    fun expandAll() {
        val extracted = extractAllBlocks()
        hasRestoredPersistedFolds = true
        formerCards = null
        keepOpen(emptySet())

        memory.forgetLost()
        withBatchUpdate {
            collapsedCards().forEach { editor.foldingModel.removeFoldRegion(it) }
            expandStandardFolds()
            syncVirtualFoldHandles(extracted, collapsedRanges = emptySet())
        }
        recordAndPersistCards(extracted.blocks)
    }

    /**
     * Shows the blocks that are the same as in the [former] version of the file as cards, and the code of all others.
     *
     * @param base When that version was current, as the end of a sentence with "since".
     * @return what the user is to be told.
     */
    fun collapseUnchanged(former: TextVersion, base: String): String {
        if (!hasRestoredPersistedFolds || memory.hasDeletedCards) syncFolding()
        val all = extractBlocks()
        val current = TextVersion.of(SemanticBlockFactory.readLines(editor.document), all.blocks, commentSyntax())
        val changes = ChangedBlocks.find(former, current)
        val before = formerCards?.keys ?: memory.collapsedKeys
        showOnly(annotated(all), changes.cards.mapTo(mutableSetOf()) { it.startLine to it.endLine }, changes.openLines.toSet())
        val after = memory.collapsedKeys
        formerCards = if (before == after) null else FormerCards(before, after, editor.document.modificationStamp)
        return changes.describe(base) + if (before == after) "" else " Run the command again to go back."
    }

    /**
     * Shows the cards that there were before [collapseUnchanged]. Returns `false` if it was not called, or if the text or the
     * cards have changed since.
     */
    fun restoreFormerCards(): Boolean {
        val former = formerCards ?: return false
        if (former.stamp != editor.document.modificationStamp || former.replacedBy != memory.collapsedKeys) return false
        formerCards = null
        val extracted = extractAllBlocks()
        showOnly(extracted, rangesOf(extracted.blocks, former.keys), openLines = emptySet())
        val missingKeys = former.keys - identityKeys(extracted.blocks).toSet()
        if (missingKeys.isNotEmpty() && hasSyntaxErrors()) {
            memory.awaitBlocks(missingKeys)
            persistCards()
        }
        return true
    }

    /** Collapses the blocks on [collapsedRanges] and expands all others, together with the folds of the IDE on [openLines]. */
    private fun showOnly(extracted: ExtractedBlocks, collapsedRanges: Set<Pair<Int, Int>>, openLines: Set<Int>) {
        memory.forgetLost()
        withBatchUpdate {
            // Including those whose block is missing because of a syntax error: nobody knows what they hide
            collapsedCards().forEach { editor.foldingModel.removeFoldRegion(it) }
            clearVirtualFoldHandles()
            expandStandardFolds { (startLine, endLine) ->
                (startLine..endLine).any { it in openLines } || collapsedRanges.any { startLine >= it.first && endLine <= it.second }
            }
            extracted.blocks.filter { it.startLine to it.endLine in collapsedRanges }.forEach(::addCardRegion)
            addVirtualFoldHandles(extracted, cardRanges())
        }
        recordCards(extracted.blocks)
        // Until any block was found in the file, those that were collapsed when it was closed are still to be restored
        if (hasRestoredPersistedFolds) persistCards()
        keepOpen(openLines)
    }

    /** Expands the folds on [lines] again whenever the IDE creates them collapsed. */
    private fun keepOpen(lines: Set<Int>) {
        linesToKeepOpen.forEach { it.dispose() }
        linesToKeepOpen = lines.map(editor.document::markLine)
    }

    /**
     * The IDE creates its folds some time after a file was opened, and other ones after an edit. It collapses some of them, for
     * example those of imports.
     *
     * @param collapsed Folds that were just collapsed, and whether the user has done it.
     */
    private fun expandLinesToKeepOpen(collapsed: Map<FoldRegion, Boolean>) {
        val foldingManager = CodeFoldingManager.getInstance(editor.project ?: return)
        val lines = linesToKeepOpen.mapNotNullTo(mutableSetOf()) { it.liveLines()?.first }
        val hiding = collapsed.filterKeys { fold ->
            fold.isValid && !fold.isExpanded && fold.liveLines().let { (startLine, endLine) -> (startLine..endLine).any { it in lines } }
        }
        // Also with "Fold Selection", which creates the fold itself
        if (hiding.any { (fold, isByUser) -> isByUser || foldingManager.isCollapsedByDefault(fold) == null }) {
            keepOpen(emptySet())
        } else if (hiding.isNotEmpty()) {
            withBatchUpdate { hiding.keys.forEach { it.isExpanded = true } }
        }
    }

    private fun collapsedCards(): List<CustomFoldRegion> = collapsedCards(editor)

    /** Removes all cards but those whose block is only missing in [blocks] because of a syntax error elsewhere. */
    private fun removeCards(blocks: List<SemanticBlock>) {
        val cards = collapsedCards()
        val missing = cards.filter { blockOf(it, blocks) == null }
        val kept = memory.keepable(missing, hasErrors = missing.isNotEmpty() && hasSyntaxErrors())
        cards.filter { it !in kept }.forEach { editor.foldingModel.removeFoldRegion(it) }
    }

    /** @param isAffected Whether to expand a fold on the given lines. */
    private fun expandStandardFolds(isAffected: (Pair<Int, Int>) -> Boolean = { true }) {
        editor.foldingModel.allFoldRegions
            .filter {
                it !is CustomFoldRegion &&
                    !it.isExpanded &&
                    it.getUserData(SplitCommentController.SPLIT_COMMENT_FOLD_KEY) != true &&
                    isAffected(it.liveLines())
            }
            .forEach { it.isExpanded = true }
    }

    /**
     * Expands a single collapsed [CustomFoldRegion] card by removing it from the folding model.
     */
    fun expandRegion(region: CustomFoldRegion) = expandRegions(listOf(region))

    /** Expands several cards at once. */
    internal fun expandRegions(regions: List<CustomFoldRegion>) {
        if (removeRegions(regions)) completeExpansion()
    }

    /** Removes cards without analyzing the text. If there are any, [completeExpansion] has to follow. */
    private fun removeRegions(regions: List<CustomFoldRegion>): Boolean {
        val cards = regions.filter { it.isValid }
        if (cards.isEmpty()) return false
        withBatchUpdate { cards.forEach { editor.foldingModel.removeFoldRegion(it) } }
        memory.forget(cards)
        persistCards()
        return true
    }

    private fun completeExpansion() {
        if (memory.hasDeletedCards) return syncFolding()
        val extracted = extractAllBlocks()
        withBatchUpdate { addVirtualFoldHandles(extracted, cardRanges()) }
        recordAndPersistCards(extracted.blocks)
    }

    private fun cardRanges(): Set<Pair<Int, Int>> = collapsedCards().mapTo(mutableSetOf()) { it.liveLines() }

    /**
     * Expands the cards hiding [caret] after it was moved there by something that does not know about them, such as "Go to
     * Declaration", the search, or the debugger. The platform tries to unfold the target itself, but cannot expand cards.
     *
     * Clicking next to a card leads to its start, which therefore does not count. Neither do basic editor actions, which
     * treat a card as a single line, but may pass by code inside of it.
     *
     * @param isNew Whether the caret was added to others. It gets a selection next, which would grow to the whole card.
     */
    private fun revealCaret(caret: Caret, isNew: Boolean) {
        if (isUpdating || isEditorActionRunning || editor.isDisposed || !caret.isValid) return
        val offset = caret.offset
        val card = visibleCards(editor).firstOrNull { offset in it.startOffset..it.endOffset } ?: return
        if (offset == card.startOffset && !isNew) return
        val application = ApplicationManager.getApplication()
        if (application.isWriteAccessAllowed) {
            // The text is being changed at the same time, for example by Undo
            application.invokeLater { revealCaret(caret, isNew) }
            return
        }
        // Including nested ones starting right at the caret, where links in stack traces lead to
        val hidden = collapsedCards().filter { offset in it.startOffset..it.endOffset }
        if (!removeRegions(hidden) || isCompletingExpansion) return
        // Selecting all occurrences of a word adds hundreds of carets in a row
        isCompletingExpansion = true
        application.invokeLater {
            isCompletingExpansion = false
            if (!editor.isDisposed) completeExpansion()
        }
    }

    /**
     * Whether the user is writing on a line that belongs to [block] but not to its [card] yet, such as a comment above it,
     * which would disappear under their hands if the card included it already.
     */
    private fun isWritingNextTo(card: CustomFoldRegion, block: SemanticBlock): Boolean =
        caretsIn(block.startLine to block.endLine).any { it.offset !in card.startOffset..card.endOffset }

    /** Whether collapsing the lines of [range] would hide a caret in the middle of them. */
    private fun holdsCaret(range: Pair<Int, Int>): Boolean = caretsIn(range).isNotEmpty()

    private fun caretsIn(range: Pair<Int, Int>): List<Caret> {
        val start = editor.document.getLineStartOffset(range.first)
        val end = editor.document.getLineEndOffset(range.second)
        return editor.caretModel.allCarets.filter { it.offset > start && it.offset < end }
    }

    /** @param regions Collapsed folds, and whether the user collapsed them. */
    private fun convertCollapsedFoldsToCards(regions: Map<FoldRegion, Boolean>) {
        if (editor.document.lineCount == 0) return
        if (memory.hasDeletedCards) syncFolding()
        val extracted = extractAllBlocks()
        val blocks = extracted.blocks
        if (blocks.isEmpty()) return

        val bodies = bodyIndex()
        // Cards take the place of folds, possibly including others that were collapsed at the same time
        val matches = regions.filterKeys { it.isValid && !it.isExpanded }.mapNotNull { (stdRegion, isByUser) ->
            val (startLine, endLine) = stdRegion.liveLines()
            val matched = matchBlockForFold(blocks, startLine, endLine, bodies::bodyOpenLine)
                // Folds within a line have no arrow
                ?: if (isByUser && startLine < endLine) {
                    matchBlockForArrow(blocks, startLine, endLine) { extracted.headerLines(it, bodies) }
                } else {
                    null
                }
            matched?.let { stdRegion to it }
        }
        var convertedAny = false
        withBatchUpdate {
            for ((stdRegion, matched) in matches) {
                if (addCardRegion(matched) == null && findCard(editor, matched.startLine, matched.endLine) == null) continue

                // Keep the IDE's nested { ... } fold expanded underneath the card
                if (stdRegion.isValid) stdRegion.isExpanded = true
                convertedAny = true
            }
            if (convertedAny) addVirtualFoldHandles(extracted, cardRanges())
        }
        if (convertedAny) {
            recordAndPersistCards(blocks)
        }
    }

    private fun addCardRegion(block: SemanticBlock): CustomFoldRegion? {
        val document = editor.document
        val lineCount = document.lineCount
        if (block.startLine !in 0 until lineCount || block.endLine !in block.startLine until lineCount) {
            return null
        }
        removeFoldsRulingOutCard(document.getLineStartOffset(block.startLine), document.getLineEndOffset(block.endLine))

        val renderer = SemanticCardFoldRenderer(block) { region ->
            if (!editor.isDisposed) {
                expandRegion(region)
            }
        }
        return editor.foldingModel.addCustomLinesFolding(block.startLine, block.endLine, renderer)
    }

    /**
     * Removes the standard folds a card at these offsets would replace or that keep the platform from accepting it: all but
     * those inside of the card and those extending beyond it on both sides. They are common where blocks end together, such
     * as the last statement of a Python function, or meet on a line like `} catch (...) {`. The IDE adds its folds again when
     * the text changes and they fit; until then, the blocks have handles of the plugin.
     */
    private fun removeFoldsRulingOutCard(startOffset: Int, endOffset: Int) {
        val foldingModel = editor.foldingModel as? FoldingModelEx ?: return
        for (fold in foldingModel.getRegionsOverlappingWith(startOffset, endOffset)) {
            if (fold is CustomFoldRegion) continue
            val isAround = fold.startOffset < startOffset && fold.endOffset > endOffset
            val isInside = fold.startOffset >= startOffset && fold.endOffset <= endOffset &&
                fold.endOffset - fold.startOffset < endOffset - startOffset
            if (!isAround && !isInside) foldingModel.removeFoldRegion(fold)
        }
    }

    private fun syncVirtualFoldHandles(extracted: ExtractedBlocks, collapsedRanges: Set<Pair<Int, Int>>) {
        clearVirtualFoldHandles()
        addVirtualFoldHandles(extracted, collapsedRanges)
    }

    /** Lets the user collapse all blocks but those in [collapsedRanges]. */
    private fun addVirtualFoldHandles(extracted: ExtractedBlocks, collapsedRanges: Set<Pair<Int, Int>>) {
        val bodies = bodyIndex()
        removeCommentFoldsAcross(extracted.virtualRanges, bodies)
        val folds = FoldIndex(editor)
        val handles = managedVirtualFolds.filter { it.isValid }.mapTo(mutableSetOf()) { it.startOffset to it.endOffset }
        val blocksByEndLine = extracted.blocks.groupBy { it.endLine }
        for (block in extracted.blocks) {
            val range = block.startLine to block.endLine
            if (range in collapsedRanges) continue
            if (range in extracted.virtualRanges || !hasFoldOfItsOwn(block, blocksByEndLine.getValue(block.endLine), folds, bodies)) {
                addVirtualFoldHandle(block, extracted.headerLines(block, bodies), folds, handles, bodies)
            }
        }
    }

    /**
     * Whether collapsing one of the IDE's folds collapses [block] rather than another one of [blocksEndingTogether].
     * Comment-delimited blocks never have such a fold.
     */
    private fun hasFoldOfItsOwn(
        block: SemanticBlock,
        blocksEndingTogether: List<SemanticBlock>,
        folds: FoldIndex,
        bodies: BlockBodyIndex,
    ): Boolean = folds.startLinesOfFoldsEndingAt(block.endLine).any {
        matchBlockForFold(blocksEndingTogether, it, block.endLine, bodies::bodyOpenLine) === block
    }

    /**
     * Removes the IDE's folds of consecutive comments that begin or end in the middle of one of [ranges], such as from the
     * `@end` of a step to the description of the next one. The platform would refuse to fold the step because of them.
     */
    private fun removeCommentFoldsAcross(ranges: Set<Pair<Int, Int>>, bodies: BlockBodyIndex) {
        if (ranges.isEmpty()) return
        for (fold in editor.foldingModel.allFoldRegions) {
            if (fold is CustomFoldRegion || !fold.isValid || fold in managedVirtualFolds) continue
            val (startLine, endLine) = fold.liveLines()
            val isAcross = ranges.any { (first, last) ->
                (startLine < first && endLine in first until last) || (startLine in (first + 1)..last && endLine > last)
            }
            if (isAcross && bodies.isOnlyComments(startLine..endLine)) editor.foldingModel.removeFoldRegion(fold)
        }
    }

    /**
     * @param headerLines Lines on which the code of [block] starts, see [BlockBodyIndex.headerLines].
     * @param handles Offsets of the handles that existed before.
     */
    private fun addVirtualFoldHandle(
        block: SemanticBlock,
        headerLines: List<Int>,
        folds: FoldIndex,
        handles: Set<Pair<Int, Int>>,
        bodies: BlockBodyIndex,
    ) {
        val document = editor.document
        if (block.startLine !in 0 until document.lineCount || block.endLine !in (block.startLine + 1) until document.lineCount) {
            return
        }
        // The arrow next to a comment that the IDE folds, such as Javadoc, belongs to the comment
        val firstLine = headerLines.firstOrNull()?.takeIf { it < block.endLine && folds.hasFoldStartingAt(block.startLine) } ?: block.startLine
        val lastHeaderLine = headerLines.lastOrNull()?.takeIf { it < block.endLine } ?: firstLine
        val endOffset = document.getLineEndOffset(block.endLine)
        // Around a card ending together with the block, a fold has to include the following line break
        val possibleEnds = endOffset..(endOffset + 1).coerceAtMost(document.textLength)
        val startOffset = document.getLineStartOffset(firstLine)
        if (possibleEnds.any { folds.contains(startOffset, it) }) return

        // Another fold may be in the way at the start of the line
        val otherStarts = setOf(firstLine, lastHeaderLine)
            .flatMap { line -> bodies.foldableColumns(line).map { document.getLineStartOffset(line) + it } }
        val possibleRanges = (listOf(startOffset) + otherStarts).flatMap { start -> possibleEnds.map { start to it } }
        if (possibleRanges.any { it in handles }) return
        val fold = possibleRanges.filterNot { (start, end) -> folds.contains(start, end) }
            .firstNotNullOfOrNull { (start, end) -> editor.foldingModel.addFoldRegion(start, end, block.summary) } ?: return
        fold.isExpanded = true
        managedVirtualFolds.add(fold)
        folds.add(fold)
    }

    private fun bodyIndex(): BlockBodyIndex =
        BlockBodyIndex(SemanticBlockFactory.readLines(editor.document), commentSyntax())

    private fun commentSyntax(): CommentSyntax =
        SemanticLanguageRegistry.forEditor(editor)?.commentSyntax ?: CommentSyntax.C_STYLE

    private fun clearVirtualFoldHandles() {
        managedVirtualFolds.filter { it.isValid }.forEach { editor.foldingModel.removeFoldRegion(it) }
        managedVirtualFolds.clear()
    }

    /**
     * Collapses the semantic block matching [startLine]..[endLine] into its summary card.
     */
    fun collapseRange(startLine: Int, endLine: Int) {
        if (memory.hasDeletedCards) syncFolding()
        val blocks = extractAllBlocks().blocks
        val matched = matchBlockForFold(blocks, startLine, endLine) ?: return
        withBatchUpdate {
            addCardRegion(matched)
        }
        recordAndPersistCards(blocks)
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

        val block = blockOf(region, extractAllBlocks().blocks) ?: return
        SemanticFreshnessService.getInstance(project).markFresh(editor.document, block)
        renderer.freshnessOverride = FreshnessStatus.FRESH
        region.repaint()
    }

    /** Lines of the header of [block], which is the marker in case of a comment-delimited one. */
    private fun ExtractedBlocks.headerLines(block: SemanticBlock, bodies: BlockBodyIndex): List<Int> =
        if (isCommentDelimited(block)) listOf(block.startLine) else bodies.headerLines(block)

    /** Analyzes the current text. Blocks on a single line are left out, as there is nothing to collapse. */
    private fun extractAllBlocks(): ExtractedBlocks = annotated(extractBlocks())

    /** Analyzes the current text without judging the descriptions. */
    private fun extractBlocks(): ExtractedBlocks {
        val document = editor.document
        if (document.lineCount == 0) return ExtractedBlocks(emptyList(), emptySet())

        val psiFile = editor.project?.takeUnless { it.isDisposed }?.let(PsiDocumentManager::getInstance)?.run {
            if (isUncommited(document)) commitDocument(document)
            getPsiFile(document)
        }
        return BlockExtraction.extract(document, psiFile, SemanticLanguageRegistry.forEditor(editor))
    }

    /** The [extracted] blocks that can be collapsed, together with what is known about their descriptions. */
    private fun annotated(extracted: ExtractedBlocks): ExtractedBlocks {
        val blocks = extracted.blocks.filter { it.startLine < it.endLine }
        val project = editor.project?.takeUnless { it.isDisposed }
        val annotated =
            project?.let { SemanticFreshnessService.getInstance(it).annotate(editor.document, blocks, commentSyntax()) } ?: blocks
        return ExtractedBlocks(annotated, extracted.virtualRanges)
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

    /**
     * Re-extracts blocks after a drag-and-drop reorder and collapses all blocks matching
     * [collapsedRanges] while refreshing virtual fold handles.
     */
    fun applyCollapsedRanges(collapsedRanges: Set<Pair<Int, Int>>) {
        val extracted = extractAllBlocks()
        hasRestoredPersistedFolds = true

        withBatchUpdate {
            removeCards(extracted.blocks)
            for (block in extracted.blocks) {
                if ((block.startLine to block.endLine) in collapsedRanges) {
                    addCardRegion(block)
                }
            }
            syncVirtualFoldHandles(extracted, collapsedRanges)
        }
        recordAndPersistCards(extracted.blocks)
    }

    /** Whether the code can only be parsed in part, or a comment or string that was never closed extends to its end. */
    private fun hasSyntaxErrors(): Boolean {
        val project = editor.project ?: return false
        if (project.isDisposed) return false
        val psiFile = PsiDocumentManager.getInstance(project).getPsiFile(editor.document) ?: return false
        if (PsiTreeUtil.hasErrorElements(psiFile)) return true
        val lastElement = psiFile.findElementAt(psiFile.textLength - 1) ?: return false
        val lastComment = PsiTreeUtil.getParentOfType(lastElement, PsiComment::class.java, false)?.text
        if (lastComment != null) return lastComment.startsWith("/*") && !lastComment.endsWith("*/")
        return commentSyntax().multiLineStringDelimiters.any { lastElement.text.split(it).size == 2 }
    }

    /** Returns the lines of the blocks that were collapsed when the file was closed. */
    private fun restorePersistedRanges(blocks: List<SemanticBlock>): Set<Pair<Int, Int>> {
        val project = editor.project ?: return emptySet()
        if (project.isDisposed) return emptySet()
        val fileKey = FoldStatePersistenceService.resolveFileKey(project, editor) ?: return emptySet()
        val savedKeys = FoldStatePersistenceService.getInstance(project).getCollapsedKeys(fileKey)
            .mapTo(mutableSetOf()) { it.removePrefix(fileKey) }
        val missingKeys = savedKeys - identityKeys(blocks).toSet()
        if (missingKeys.isNotEmpty() && hasSyntaxErrors()) memory.awaitBlocks(missingKeys)
        return rangesOf(blocks, savedKeys)
    }

    private fun rangesOf(blocks: List<SemanticBlock>, keys: Set<String>): Set<Pair<Int, Int>> =
        FoldStatePersistenceService.resolveCollapsedRanges("", blocks, keys)

    /** Without the path of the file, which may be renamed while it is open. */
    private fun identityKeys(blocks: List<SemanticBlock>): List<String> =
        BlockContentHasher.computeIdentityKeys("", blocks).map { it.toStorageKey() }

    private fun recordAndPersistCards(blocks: List<SemanticBlock>) {
        if (editor.isDisposed) return
        recordCards(blocks)
        persistCards()
    }

    private fun recordCards(blocks: List<SemanticBlock>) {
        val cards = collapsedCards()
        val keys = if (cards.isEmpty()) emptyMap() else blocks.zip(identityKeys(blocks)).toMap()
        memory.record(cards.associateWith { card -> blockOf(card, blocks)?.let(keys::get) }, keys.values.toSet())
    }

    private fun persistCards() {
        val project = editor.project ?: return
        if (project.isDisposed) return
        val fileKey = FoldStatePersistenceService.resolveFileKey(project, editor) ?: return
        val keys = memory.collapsedKeys.mapTo(LinkedHashSet()) { fileKey + it }
        FoldStatePersistenceService.getInstance(project).setCollapsedKeys(fileKey, keys)
    }

    override fun dispose() {
        Disposer.dispose(dragHandler)
        Disposer.dispose(alarm)
        Disposer.dispose(analyzedBlocks)
        keepOpen(emptySet())
    }

    /**
     * Cards that were replaced by others.
     *
     * @property keys Blocks that were collapsed, see [CardMemory.collapsedKeys].
     * @property replacedBy Those collapsed instead.
     * @property stamp Modification stamp of the text at that time.
     */
    private class FormerCards(val keys: Set<String>, val replacedBy: Set<String>, val stamp: Long)

    companion object {
        val CONTROLLER_KEY: Key<SemanticFoldingController> =
            Key.create("semantic.understanding.folding.controller")

        /**
         * Returns `true` if [editor] is backed by a file handled by any registered language module.
         */
        fun isSupportedEditor(editor: Editor): Boolean = SemanticLanguageRegistry.isSupportedEditor(editor)

        /**
         * Returns `true` if [editor] is one for writing code. In others, such as diffs and the preview of search results,
         * cards would hide the very lines the user wants to see.
         */
        fun canHaveCards(editor: Editor): Boolean =
            isSupportedEditor(editor) && (editor.editorKind == EditorKind.MAIN_EDITOR || editor.editorKind == EditorKind.UNTYPED)

        /**
         * Matches a collapsed standard fold region spanning [foldStartLine]..[foldEndLine]
         * to the narrowest enclosing [SemanticBlock] ending on [foldEndLine].
         *
         * @param bodyOpenLine Last header line of a block if known (see [BlockBodyIndex]). Folds starting below it
         *   belong to code inside the block that happens to end together with it.
         */
        fun matchBlockForFold(
            blocks: List<SemanticBlock>,
            foldStartLine: Int,
            foldEndLine: Int,
            bodyOpenLine: (SemanticBlock) -> Int? = { null },
        ): SemanticBlock? {
            val exact = blocks.firstOrNull { it.startLine == foldStartLine && it.endLine == foldEndLine }
            if (exact != null) return exact

            return blocks
                .filter { it.endLine == foldEndLine && foldStartLine in it.startLine..(bodyOpenLine(it) ?: it.endLine) }
                .maxByOrNull { it.startLine }
        }

        /**
         * Matches a collapsed fold spanning [foldStartLine]..[foldEndLine] to the narrowest [SemanticBlock] that has the
         * arrow in the gutter next to one of its [headerLines], in case [matchBlockForFold] finds none.
         *
         * The gutter has one arrow per line, that of the shortest fold. The IDE folds the branches of `if ... else` and
         * `try ... catch` one by one, the comments of a step without its code, and one-line functions in two parts, so that
         * this fold may end anywhere in the block. It may also include the first line of the next one, as in `}, |error| {`.
         */
        fun matchBlockForArrow(
            blocks: List<SemanticBlock>,
            foldStartLine: Int,
            foldEndLine: Int,
            headerLines: (SemanticBlock) -> List<Int>,
        ): SemanticBlock? = blocks
            .filter { foldStartLine in it.startLine..it.endLine && foldEndLine <= it.endLine + 1 }
            .filter { foldStartLine in headerLines(it) }
            .minByOrNull { it.endLine - it.startLine }

        /**
         * Finds the up-to-date version of [cardBlock], whose card now covers [liveLines], among freshly extracted
         * [blocks]. Falls back to the same construct ending on the same line, whose first line changes when a
         * leading comment or annotation is added or removed.
         */
        internal fun rematchCard(
            cardBlock: SemanticBlock,
            liveLines: Pair<Int, Int>,
            blocks: List<SemanticBlock>,
        ): SemanticBlock? {
            val (startLine, endLine) = liveLines
            blocks.firstOrNull { it.startLine == startLine && it.endLine == endLine }?.let { return it }

            val similar = blocks.filter {
                it.endLine == endLine && it.kind == cardBlock.kind && it.symbolName == cardBlock.symbolName
            }
            val codeLine = cardBlock.annotationTargetLine + startLine - cardBlock.startLine
            // Annotations count as code, but nothing else tells an unnamed block apart from one around it
            return similar.firstOrNull { it.annotationTargetLine == codeLine }
                ?: similar.lastOrNull { it.symbolName != null && it.startLine <= startLine }
        }

        /** Returns the block [card] stands for among all current [blocks], if it can be found. */
        internal fun blockOf(card: CustomFoldRegion, blocks: List<SemanticBlock>): SemanticBlock? =
            rematchCard((card.renderer as SemanticCardFoldRenderer).block, card.liveLines(), blocks)

        /** Returns all blocks of the current text of [editor], or an empty list if it has no controller. */
        internal fun currentBlocks(editor: Editor): List<SemanticBlock> =
            editor.getUserData(CONTROLLER_KEY)?.extractAllBlocks()?.blocks.orEmpty()

        /** Returns every collapsed semantic card in [editor]. */
        internal fun collapsedCards(editor: Editor): List<CustomFoldRegion> =
            editor.foldingModel.allFoldRegions
                .filterIsInstance<CustomFoldRegion>()
                .filter { it.isValid && it.renderer is SemanticCardFoldRenderer }

        /** Returns the collapsed cards of [editor] that are not hidden in other folds. */
        internal fun visibleCards(editor: Editor): List<CustomFoldRegion> =
            (editor.foldingModel as? FoldingModelEx)?.fetchTopLevel().orEmpty()
                .filterIsInstance<CustomFoldRegion>()
                .filter { it.isValid && it.renderer is SemanticCardFoldRenderer }

        /** Returns the collapsed card currently covering exactly [startLine]..[endLine], if any. */
        internal fun findCard(editor: Editor, startLine: Int, endLine: Int): CustomFoldRegion? =
            collapsedCards(editor).firstOrNull { it.liveLines() == startLine to endLine }

        /**
         * Collapses all semantic blocks in [editor] into their summary cards.
         */
        fun collapseAll(editor: Editor) {
            attachTo(editor)?.collapseAll()
        }

        /** Returns the controller of [editor], a new one if there is none yet, or `null` if the editor cannot have cards. */
        internal fun attachTo(editor: Editor): SemanticFoldingController? {
            editor.getUserData(CONTROLLER_KEY)?.let { return it }
            if (!canHaveCards(editor)) return null
            val controller = SemanticFoldingController(editor)
            editor.putUserData(CONTROLLER_KEY, controller)
            controller.install()
            return controller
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
                collapsedCards(editor).forEach { editor.foldingModel.removeFoldRegion(it) }
            }
        }

        /**
         * Expands a single collapsed semantic card [region] in [editor].
         */
        fun expandRegion(editor: Editor, region: CustomFoldRegion) = expandRegions(editor, listOf(region))

        /** Expands several collapsed cards in [editor] at once. */
        internal fun expandRegions(editor: Editor, regions: List<CustomFoldRegion>) {
            val controller = editor.getUserData(CONTROLLER_KEY)
            if (controller != null) {
                controller.expandRegions(regions)
                return
            }
            editor.foldingModel.runBatchFoldingOperation {
                regions.filter { it.isValid }.forEach { editor.foldingModel.removeFoldRegion(it) }
            }
        }

        /**
         * Collapses the semantic block matching [startLine]..[endLine] in [editor] into its card.
         */
        fun collapseRange(editor: Editor, startLine: Int, endLine: Int) {
            val controller = editor.getUserData(CONTROLLER_KEY) ?: return
            controller.collapseRange(startLine, endLine)
        }

        /**
         * Records that [comment], the new description of the block on lines [startLine]..[endLine], was written for the code
         * hashed to [bodyHash], which the user has changed since unless it [isUpToDate].
         */
        internal fun markDescribed(
            editor: Editor,
            startLine: Int,
            endLine: Int,
            comment: String,
            bodyHash: String,
            isUpToDate: Boolean,
        ) {
            val service = SemanticFreshnessService.getInstance(editor.project ?: return)
            val block = currentBlocks(editor)
                .firstOrNull { it.startLine == startLine && it.endLine == endLine && it.hasExplicitDescription }
            if (block != null) {
                // The description may be next to other comments that change what the hash covers
                service.markFresh(editor.document, block, bodyHash.takeUnless { isUpToDate })
            } else {
                service.expectDescription(editor.document, comment, bodyHash)
            }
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
            ModelAvailability.refresh()
            controller.syncFolding()
        }
    }
}
