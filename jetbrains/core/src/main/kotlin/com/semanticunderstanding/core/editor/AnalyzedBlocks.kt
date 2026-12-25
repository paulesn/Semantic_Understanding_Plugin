package com.semanticunderstanding.core.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.RangeMarker
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.messages.Topic
import com.semanticunderstanding.core.blocks.SemanticBlock

/**
 * A block found by the latest analysis of an editor. Follows its code while that is edited, until it is analyzed again.
 *
 * @property key Identifies the block as long as it keeps its name and description, see
 *   [BlockContentHasher.computeIdentityKeys][com.semanticunderstanding.core.freshness.BlockContentHasher.computeIdentityKeys].
 *   Does not contain the path of the file.
 * @property isCommentDelimited Whether it consists of the lines between two comments, such as `@step` and `@end`.
 */
class AnalyzedBlock internal constructor(
    block: SemanticBlock,
    val key: String,
    val isCommentDelimited: Boolean,
    private val marker: RangeMarker,
) {
    /** The block as of the latest analysis, with the lines it had back then. */
    @Volatile
    var block: SemanticBlock = block
        private set

    /** 0-based lines the block is on by now, or `null` if there is nothing left of it, or too little to be a block. */
    @get:RequiresReadLock
    val liveLines: IntRange?
        get() = marker.liveLines()?.takeIf { it.first < it.last }

    /** Takes over the details of [newer] and returns `true` if that is the same block on the same lines. */
    internal fun update(newer: SemanticBlock, newKey: String, isNewCommentDelimited: Boolean): Boolean {
        val isSame = key == newKey && isCommentDelimited == isNewCommentDelimited && block.kind == newer.kind &&
            block.header == newer.header && block.freshness == newer.freshness &&
            liveLines == newer.startLine..newer.endLine
        if (isSame) block = newer
        return isSame
    }

    internal fun dispose() = marker.dispose()
}

/**
 * The blocks found by the latest analysis of [editor], for everything that shows or looks up blocks without analyzing the
 * text itself, such as menus and views built in the background.
 */
class AnalyzedBlocks internal constructor(private val editor: Editor) : Disposable {

    /** All blocks, ordered by start line, then larger blocks first. The list itself never changes. May be read on any thread. */
    @Volatile
    var all: List<AnalyzedBlock> = emptyList()
        private set

    /**
     * Replaces the blocks by [blocks], which have at least two lines, with their [keys], and tells [BlocksListener]s if they
     * differ from the former ones. Must be called on the UI thread, with the document in the state that was analyzed.
     */
    internal fun update(blocks: List<SemanticBlock>, keys: List<String>, isCommentDelimited: (SemanticBlock) -> Boolean) {
        val former = all
        val isUnchanged = former.size == blocks.size &&
            former.indices.all { former[it].update(blocks[it], keys[it], isCommentDelimited(blocks[it])) }
        if (isUnchanged) return
        val document = editor.document
        all = blocks.zip(keys) { block, key ->
            val marker =
                document.createRangeMarker(document.getLineStartOffset(block.startLine), document.getLineEndOffset(block.endLine))
            AnalyzedBlock(block, key, isCommentDelimited(block), marker)
        }
        former.forEach { it.dispose() }
        editor.project?.takeUnless { it.isDisposed }?.messageBus?.syncPublisher(BlocksListener.TOPIC)?.blocksAnalyzed(editor)
    }

    override fun dispose() {
        val former = all
        all = emptyList()
        former.forEach { it.dispose() }
    }

    companion object {
        /** Returns the blocks of [editor], or an empty list if it was not analyzed yet or never is. */
        fun of(editor: Editor): List<AnalyzedBlock> =
            editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)?.analyzedBlocks?.all.orEmpty()
    }
}

/** Is told on the UI thread when an analysis has found other blocks in an editor than the one before. */
fun interface BlocksListener {

    /**
     * Called when blocks of [editor] were added, removed, or moved to other code, or when their name, description, or
     * freshness has changed. See [AnalyzedBlocks.of] for the current ones.
     */
    fun blocksAnalyzed(editor: Editor)

    companion object {
        /** Project-level topic. */
        @Topic.ProjectLevel
        val TOPIC: Topic<BlocksListener> = Topic(BlocksListener::class.java, Topic.BroadcastDirection.NONE)
    }
}
