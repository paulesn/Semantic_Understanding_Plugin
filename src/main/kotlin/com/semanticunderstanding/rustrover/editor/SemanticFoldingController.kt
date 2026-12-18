package com.semanticunderstanding.rustrover.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.util.Alarm
import com.semanticunderstanding.rustrover.blocks.SemanticBlock
import com.semanticunderstanding.rustrover.blocks.SemanticBlockParser
import com.semanticunderstanding.rustrover.ui.SemanticBlockHoverListener
import com.semanticunderstanding.rustrover.ui.SemanticCardFoldRenderer

/**
 * Synchronizes parsed [SemanticBlock]s with [CustomFoldRegion]s on a single Rust [Editor].
 *
 * New blocks default to expanded on file open; existing collapsed states are preserved
 * across document edits by matching `(startLine, summary)`.
 */
class SemanticFoldingController(private val editor: Editor) : Disposable {

    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, this)
    private val hoverListener = SemanticBlockHoverListener(editor)

    private val documentListener = object : DocumentListener {
        override fun documentChanged(event: DocumentEvent) {
            scheduleSync()
        }
    }

    /**
     * Attaches listeners to [editor] and performs the initial folding synchronization.
     */
    fun install() {
        editor.addEditorMouseMotionListener(hoverListener, this)
        editor.document.addDocumentListener(documentListener, this)
        // Run after built-in CodeFoldingManager passes so custom regions aren't blocked.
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
     * Re-parses the document and updates semantic [CustomFoldRegion]s in [editor].
     */
    fun syncFolding() {
        val document = editor.document
        val lineCount = document.lineCount
        if (lineCount == 0) return

        val blocks = SemanticBlockParser.parse(document.charsSequence)
            .filter { it.startLine in 0 until lineCount && it.endLine in it.startLine until lineCount }

        val foldingModel = editor.foldingModel
        foldingModel.runBatchFoldingOperation {
            val existingCustom = foldingModel.allFoldRegions
                .filterIsInstance<CustomFoldRegion>()
                .filter { it.renderer is SemanticCardFoldRenderer }

            val collapsedKeys = existingCustom
                .filter { !it.isExpanded }
                .mapTo(mutableSetOf()) { region ->
                    val block = (region.renderer as SemanticCardFoldRenderer).block
                    block.startLine to block.summary
                }

            existingCustom.forEach { foldingModel.removeFoldRegion(it) }

            for (block in blocks) {
                val blockStartOffset = document.getLineStartOffset(block.startLine)
                val blockEndOffset = document.getLineEndOffset(block.endLine)
                // Remove any overlapping standard FoldRegion (e.g., built-in // region fold)
                // so addCustomLinesFolding does not return null.
                foldingModel.allFoldRegions
                    .filter { it !is CustomFoldRegion && it.startOffset == blockStartOffset && it.endOffset == blockEndOffset }
                    .forEach { foldingModel.removeFoldRegion(it) }

                val region = foldingModel.addCustomLinesFolding(
                    block.startLine,
                    block.endLine,
                    SemanticCardFoldRenderer(block),
                )
                if (region != null) {
                    val shouldCollapse = (block.startLine to block.summary) in collapsedKeys
                    region.isExpanded = !shouldCollapse
                }
            }
        }
    }

    override fun dispose() {
        Disposer.dispose(alarm)
    }

    companion object {
        /**
         * Returns `true` if [editor] is backed by a Rust source file (`.rs`).
         */
        fun isRustEditor(editor: Editor): Boolean {
            val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return false
            return file.extension.equals("rs", ignoreCase = true) ||
                file.fileType.name.equals("Rust", ignoreCase = true)
        }

        /**
         * Collapses all semantic block fold regions in [editor] into their summary cards.
         */
        fun collapseAll(editor: Editor) {
            setAllExpanded(editor, expanded = false)
        }

        /**
         * Expands all semantic block fold regions in [editor].
         */
        fun expandAll(editor: Editor) {
            setAllExpanded(editor, expanded = true)
        }

        private fun setAllExpanded(editor: Editor, expanded: Boolean) {
            val foldingModel = editor.foldingModel
            foldingModel.runBatchFoldingOperation {
                foldingModel.allFoldRegions
                    .filterIsInstance<CustomFoldRegion>()
                    .filter { it.renderer is SemanticCardFoldRenderer }
                    .forEach { it.isExpanded = expanded }
            }
        }
    }
}
