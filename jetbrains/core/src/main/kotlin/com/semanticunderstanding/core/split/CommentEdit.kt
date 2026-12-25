package com.semanticunderstanding.core.split

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.semanticunderstanding.core.editor.CollectSemanticBlockHelper
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry

/** Finds the comments in the current text of [editor]. */
internal class EditorComments(private val editor: Editor) {

    private val text get() = editor.document.charsSequence
    private val syntax get() = SemanticLanguageRegistry.forEditor(editor)?.commentSyntax ?: CommentSyntax.C_STYLE

    /** Returns the comments that can be shown in the pane, in line order. */
    fun find(includeStandalone: Boolean): List<InlineCommentEntry> =
        InlineCommentExtractor.extract(text, syntax, includeStandalone, CollectSemanticBlockHelper.commentSyntaxResolver(editor))

    /** Explains why [line], which has no comment in the pane, cannot get one, or returns `null` if it can. */
    fun obstacleTo(line: Int): String? {
        val syntaxAt = CollectSemanticBlockHelper.commentSyntaxResolver(editor)
        return when {
            !InlineCommentExtractor.canAppendComment(text, line, syntax, syntaxAt) -> "A comment on this line would change the code."
            InlineCommentExtractor.hasComment(text, line, syntax, syntaxAt) ->
                "This line already has a comment, which stays in the code."
            else -> null
        }
    }

    /** Plans to give [line] the comment [newText], replacing [entry] if there is one already. */
    fun plan(line: Int, entry: InlineCommentEntry?, newText: String): CommentEditPlan? {
        val lineStart = editor.document.getLineStartOffset(line)
        val lineText = text.subSequence(lineStart, editor.document.getLineEndOffset(line)).toString()
        // The end of a line may be in another syntax than its beginning, as in `return <div>`
        val syntax = if (entry != null) syntax else CollectSemanticBlockHelper.commentSyntaxAt(editor, lineStart + lineText.trimEnd().length)
        return InlineCommentExtractor.computeCommentEdit(lineText, lineStart, entry, newText, syntax)
    }
}

/**
 * A comment being changed or written in the pane. Finds its line again when the document has been changed in the
 * meantime, for example by a description inserted above it or by `git checkout`.
 *
 * @param entry The existing comment to be changed, if any.
 */
internal class CommentEdit(
    private val project: Project,
    private val editor: Editor,
    line: Int,
    entry: InlineCommentEntry?,
) {

    private val document = editor.document
    private val file = FileDocumentManager.getInstance().getFile(document)
    private val comments = EditorComments(editor)

    /** Text of the comment when the edit began; empty for a new one. */
    val initialText: String = entry?.text.orEmpty()

    private val original = describe(line, entry)
    private val wasUnique = describeLines(entriesByLine()).count { it == original } == 1
    private val marker: RangeMarker =
        document.createRangeMarker(document.getLineStartOffset(line), document.getLineEndOffset(line), true)

    /** Line of the comment, or where it was last if its text has been replaced. */
    var line: Int = line
        get() {
            // A line break inserted into the line leaves its comment on the last part
            if (marker.isValid) field = document.getLineNumber(marker.endOffset)
            return field.coerceAtMost((document.lineCount - 1).coerceAtLeast(0))
        }
        private set

    /**
     * Applies the edit to the current text as a single step for "Undo". A blank [text] removes the comment.
     *
     * @return why [text] was not saved, or `null` if the document contains it.
     */
    fun commit(text: String): String? {
        val newText = text.trim()
        // Merely clicking a comment must not normalize its spacing
        if (newText == initialText) return null
        if (!isWritable()) return notWritable()

        val entries = entriesByLine()
        val lines = describeLines(entries)
        val target = locate(lines)?.takeIf { original.comment != null || comments.obstacleTo(it) == null }
        if (target == null) {
            val hasSomebodyElseDoneIt = marker.isValid && lines.getOrNull(line)?.comment.orEmpty() == newText
            return if (hasSomebodyElseDoneIt) null else lineChanged()
        }
        val plan = comments.plan(target, entries[target], newText) ?: return null
        if (document.getRangeGuard(plan.startOffset, plan.endOffset) != null) return notWritable()
        // Carets behind the comment stay there, although the document may treat the new text as inserted behind them
        val caretsBehind = editor.caretModel.allCarets.filter { original.comment != null && it.offset == plan.endOffset }
        WriteCommandAction.runWriteCommandAction(project, "Edit Inline Comment", null, {
            document.replaceString(plan.startOffset, plan.endOffset, plan.replacement)
            caretsBehind.forEach { it.moveToOffset(plan.startOffset + plan.replacement.length) }
        })
        return null
    }

    /** Stops following the line. */
    fun dispose() = marker.dispose()

    /** Asks the user to unlock the file if necessary. */
    private fun isWritable(): Boolean = !project.isDisposed && !editor.isViewer && file?.isValid != false &&
        FileDocumentManager.getInstance().requestWriting(document, project)

    private fun notWritable() = "The comment could not be saved because ${fileName()} cannot be changed."

    private fun lineChanged() = "The comment was not saved because its line in ${fileName()} has been changed in the meantime."

    private fun fileName() = file?.name ?: "the file"

    /** Returns the line of [lines] the edit is about, or `null` if it cannot be told for sure. */
    private fun locate(lines: List<CommentedLine>): Int? {
        val tracked = if (marker.isValid) lines.getOrNull(line) else null
        if (tracked != null && tracked.comment == original.comment) {
            // Code may change in front of a comment that stays the same, but a new comment is about the code it was written for
            if (original.comment != null || tracked.code == original.code) return line
        }
        // The line may have been moved. If there are or were several like it, it could be any: no comment is better than a wrong one
        return if (wasUnique) lines.indices.singleOrNull { lines[it] == original } else null
    }

    private fun entriesByLine(): Map<Int, InlineCommentEntry> = comments.find(includeStandalone = true).associateBy { it.line }

    private fun describeLines(entries: Map<Int, InlineCommentEntry>): List<CommentedLine> =
        List(document.lineCount) { describe(it, entries[it]) }

    private fun describe(line: Int, entry: InlineCommentEntry?): CommentedLine {
        val code = document.charsSequence.subSequence(
            document.getLineStartOffset(line),
            entry?.foldStartOffset ?: document.getLineEndOffset(line),
        )
        return CommentedLine(code.trim().replace(WHITESPACE, " "), entry?.text)
    }

    /** What identifies a line: its [code] without differences in white space and its [comment], if any. */
    private data class CommentedLine(val code: String, val comment: String?)

    private companion object {
        val WHITESPACE = Regex("""\s+""")
    }
}
