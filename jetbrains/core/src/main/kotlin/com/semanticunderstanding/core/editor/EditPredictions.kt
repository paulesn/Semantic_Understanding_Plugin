package com.semanticunderstanding.core.editor

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.editorActions.LanguageBackspaceModeOverride
import com.intellij.codeInsight.editorActions.SmartBackspaceMode
import com.intellij.codeInsight.editorActions.moveUpDown.LineMover
import com.intellij.codeInsight.editorActions.moveUpDown.LineRange
import com.intellij.codeInsight.editorActions.moveUpDown.StatementUpDownMover
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actions.EditorActionUtil
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.DocumentUtil
import com.intellij.util.text.CharArrayUtil
import com.semanticunderstanding.core.lang.CommentInsertionMode
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import java.awt.datatransfer.DataFlavor

/**
 * Predicts what the platform's editor actions are going to change for the current caret, following their
 * implementations. Where that depends on too much, the prediction rather covers more text than less.
 */
internal object EditPredictions {

    private const val INDENTATION = " \t"
    private const val WHITESPACE = " \t\n"

    /** Typing a character, or pasting something unknown. */
    fun insertText(editor: Editor): List<PendingEdit> = listOf(insertion(editor, Replacement.TEXT))

    /** Starting a new line at the caret. The one behind a replaced selection is indented again. */
    fun enter(editor: Editor): List<PendingEdit> =
        listOf(insertion(editor, if (editor.selectionModel.hasSelection()) Replacement.TEXT else Replacement.LINE_BREAK))

    /** Indenting the selected lines, or putting a tab in place of the selection. */
    fun tab(editor: Editor): List<PendingEdit> = changeLines(editor) + insertText(editor)

    /** Starting a new line above the one of the caret. */
    fun startNewLineBefore(editor: Editor): List<PendingEdit> = editor.lineStart(editor.caretOffset).let { lineStart ->
        listOf(PendingEdit(TextRange(lineStart, lineStart), Replacement.LINE_BREAK))
    }

    /** Pasting, which puts complete lines above the line at whose start they are inserted, unless there are several carets. */
    fun paste(editor: Editor): List<PendingEdit> {
        val clipboard = CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor)
        val hasCompleteLines = clipboard?.endsWith("\n") == true
        val start = editor.selectionModel.selectionStart
        val isAtLineStart = editor.lineStart(start) == start
        val isAboveLine = hasCompleteLines && isAtLineStart && editor.caretModel.caretCount == 1
        val insertion = insertion(editor, if (isAboveLine) Replacement.LINE_BREAK else Replacement.TEXT)
        return listOfNotNull(insertion, if (hasCompleteLines && !isAtLineStart) indentationBelow(editor) else null)
    }

    /**
     * The indentation of the next line of code, which the platform adjusts to pasted lines and often gets wrong. That
     * matters where the indentation is part of the code.
     */
    private fun indentationBelow(editor: Editor): PendingEdit? {
        val syntax = SemanticLanguageRegistry.forEditor(editor)?.commentSyntax
        if (syntax?.docInsertionMode != CommentInsertionMode.INSIDE_BODY_FIRST_LINE) return null
        val end = CharArrayUtil.shiftForward(editor.document.charsSequence, editor.selectionModel.selectionEnd, WHITESPACE)
        val range = TextRange(editor.lineStart(end), end)
        return if (range.isEmpty) null else PendingEdit(range, Replacement.TEXT)
    }

    /** Anything that is done to the lines of the caret or the selection as a whole, or somewhere in them. */
    fun changeLines(editor: Editor): List<PendingEdit> {
        val selection = editor.selectionModel
        val lastOffset = when {
            !selection.hasSelection() -> selection.selectionEnd
            // Nothing of the last line is selected
            editor.lineStart(selection.selectionEnd) == selection.selectionEnd -> selection.selectionEnd - 1
            else -> selection.selectionEnd
        }
        val range = TextRange(editor.lineStart(selection.selectionStart), editor.lineEnd(lastOffset))
        return listOf(PendingEdit(range, Replacement.TEXT, mayContainCards = selection.hasSelection()))
    }

    /** Commands for the selected lines that take the whole text if nothing is selected. */
    fun changeSelectedLinesOrAll(editor: Editor): List<PendingEdit> =
        if (editor.selectionModel.hasSelection()) changeLines(editor) else changeAll(editor)

    /** Changing the case of the word at the caret, or of all the code the platform finds around it if there is none. */
    fun toggleCase(editor: Editor): List<PendingEdit> {
        if (editor.selectionModel.hasSelection()) return changeLines(editor)
        val caret = editor.caretModel.currentCaret
        caret.selectWordAtCaret(true)
        val range = caret.selectionRange
        caret.removeSelection()
        return listOf(PendingEdit(range, Replacement.TEXT))
    }

    /** Cutting the selection, or the line if nothing is selected. */
    fun cut(editor: Editor): List<PendingEdit> = selectionOr(editor) { changeLines(editor) }

    fun delete(editor: Editor): List<PendingEdit> = selectionOr(editor) { offset -> removal(offset, offset + 1) }

    fun backspace(editor: Editor, previous: List<PendingEdit>): List<PendingEdit> = selectionOr(editor) { offset ->
        val text = editor.document.charsSequence
        val lineStart = editor.lineStart(offset)
        val isInIndentation = CharArrayUtil.shiftBackward(text, lineStart, offset - 1, INDENTATION) < lineStart
        val isAutoIndenting = isInIndentation && isAutoIndenting(editor)
        if (lineStart > 0 && (offset == lineStart || isAutoIndenting)) {
            // Another caret in the same indentation may have removed blank lines above already
            val start = previous.lastOrNull()?.range?.takeIf { it.endOffset >= lineStart }?.startOffset ?: lineStart
            val lineBreak = (start - 1).coerceAtLeast(0)
            val lineAbove = editor.lineStart(lineBreak)
            val removesLineAbove = isAutoIndenting && text.subSequence(lineAbove, lineBreak).isBlank()
            // Even if the caret's line is empty: having arrived behind a fold region that cannot be expanded, the
            // platform's Backspace removes that as well
            val replacement = if (lineAbove == lineBreak) Replacement.NOTHING else Replacement.TEXT
            listOf(PendingEdit(TextRange(if (removesLineAbove) lineAbove else lineBreak, offset), replacement))
        } else {
            removal(offset - 1, offset)
        }
    }

    /** Removing all whitespace before the caret, or a character if there is none. */
    fun hungryBackspace(editor: Editor, previous: List<PendingEdit>): List<PendingEdit> = selectionOr(editor) { offset ->
        val start = editor.skipWhitespaceBackward(offset)
        if (start < offset) removal(start, offset) else backspace(editor, previous)
    }

    fun deleteToWordStart(editor: Editor): List<PendingEdit> = selectionOr(editor) {
        val range = EditorActionUtil.getRangeToWordStart(editor, editor.settings.isCamelWords, true)
        removal(range.startOffset, range.endOffset)
    }

    fun deleteToWordEnd(editor: Editor, previous: List<PendingEdit>): List<PendingEdit> = when {
        previous.reachBehind(editor) -> cutLineEnd(editor, previous.end)
        editor.selectionModel.hasSelection() -> listOf(insertion(editor, Replacement.NOTHING))
        else -> {
            val range = EditorActionUtil.getRangeToWordEnd(editor, editor.settings.isCamelWords, true)
            editor.removal(range.startOffset, range.endOffset)
        }
    }

    /** Cutting back to the start of a word, which may be on another line. */
    fun killToWordStart(editor: Editor): List<PendingEdit> = editor.caretOffset.let { offset ->
        editor.removal(editor.skipWhitespaceBackward(offset) - 1, offset)
    }

    /** Cutting up to the end of a word, which may be on another line. */
    fun killToWordEnd(editor: Editor): List<PendingEdit> = editor.caretOffset.let { offset ->
        editor.removal(offset, CharArrayUtil.shiftForward(editor.document.charsSequence, offset, WHITESPACE) + 1)
    }

    fun deleteToLineStart(editor: Editor): List<PendingEdit> = selectionOr(editor) { offset ->
        val lineStart = editor.lineStart(offset)
        removal(if (offset == lineStart) offset - 1 else lineStart, offset)
    }

    fun deleteToLineEnd(editor: Editor, previous: List<PendingEdit>): List<PendingEdit> = when {
        previous.reachBehind(editor) -> cutLineEnd(editor, previous.end)
        editor.selectionModel.hasSelection() -> listOf(insertion(editor, Replacement.NOTHING))
        else -> cutLineEnd(editor)
    }

    /** Cutting everything from the caret to the end of its line, whatever is selected. */
    fun cutLineEnd(editor: Editor): List<PendingEdit> = cutLineEnd(editor, editor.caretOffset)

    private fun cutLineEnd(editor: Editor, offset: Int): List<PendingEdit> {
        val lineEnd = editor.lineEnd(offset)
        val isRestBlank = editor.document.charsSequence.subSequence(offset, lineEnd).isBlank()
        return editor.removal(offset, if (isRestBlank) lineEnd + 1 else lineEnd)
    }

    /** Cutting everything from the start of the previous line up to the caret. */
    fun cutLineBackward(editor: Editor): List<PendingEdit> = editor.caretOffset.let { offset ->
        editor.removal(editor.lineStart((editor.lineStart(offset) - 1).coerceAtLeast(0)), offset)
    }

    /** Joining the selected lines, or the caret's line and the next one, whose indentation is removed. */
    fun joinLines(editor: Editor, previous: List<PendingEdit>): List<PendingEdit> {
        val lines = changeLines(editor).single()
        // The caret's line may have been joined with following ones already
        val start = editor.lineEnd(maxOf(lines.range.startOffset, previous.end))
        val lastLineStart = maxOf(start + 1, editor.lineStart(lines.range.endOffset))
        val end = CharArrayUtil.shiftForward(editor.document.charsSequence, lastLineStart, INDENTATION)
        return editor.removal(start, end).map { it.copy(mayContainCards = lines.mayContainCards) }
    }

    /** Exchanging the characters on both sides of the caret, or the two before it at the end of a line. */
    fun transpose(editor: Editor): List<PendingEdit> = selectionOr(editor) { offset ->
        val shift = if (editor.lineEnd(offset) == offset) 1 else 0
        editor.removal(offset - 1 - shift, offset + 1 - shift).map { it.copy(replacement = Replacement.TEXT) }
    }

    fun moveLineUp(editor: Editor): List<PendingEdit> = moveLine(editor, down = false)

    fun moveLineDown(editor: Editor): List<PendingEdit> = moveLine(editor, down = true)

    fun moveStatementUp(editor: Editor): List<PendingEdit> = moveStatement(editor, down = false)

    fun moveStatementDown(editor: Editor): List<PendingEdit> = moveStatement(editor, down = true)

    private fun moveLine(editor: Editor, down: Boolean): List<PendingEdit> {
        val move = StatementUpDownMover.MoveInfo()
        // Lines with several carets are moved only once
        val carets = editor.caretModel.allCarets.distinctBy { editor.lineStart(it.offset) }
        return if (LineMover.checkLineMoverAvailable(editor, move, down)) exchange(editor, move, carets) else emptyList()
    }

    private fun moveStatement(editor: Editor, down: Boolean): List<PendingEdit> {
        val documents = PsiDocumentManager.getInstance(editor.project ?: return emptyList())
        // The action itself also looks for a mover in a write action
        return ApplicationManager.getApplication().runWriteAction(Computable {
            documents.commitDocument(editor.document)
            val file = documents.getPsiFile(editor.document)
            val move = StatementUpDownMover.MoveInfo()
            val movers = StatementUpDownMover.STATEMENT_UP_DOWN_MOVER_EP.extensionList
            if (file != null && movers.any { it.checkAvailable(editor, file, move, down) }) {
                exchange(editor, move, editor.caretModel.allCarets)
            } else {
                emptyList()
            }
        })
    }

    /**
     * Lines move past others, both of them with all the cards they contain. If there are several [carets] in these lines,
     * they are moved again, past something that is not known yet.
     */
    private fun exchange(editor: Editor, move: StatementUpDownMover.MoveInfo, carets: List<Caret>): List<PendingEdit> {
        val moved = move.toMove ?: return emptyList()
        val passed = move.toMove2 ?: return emptyList()
        val ranges = listOf(moved, passed).map { textRange(editor, it) }
        val repetitions = carets.count { caret -> ranges.any { it.intersects(caret.selectionStart, caret.selectionEnd) } } - 1
        val furthest = when {
            repetitions < 1 -> passed
            passed.startLine < moved.startLine -> LineRange((passed.startLine - repetitions).coerceAtLeast(0), passed.endLine)
            else -> LineRange(passed.startLine, (passed.endLine + repetitions).coerceAtMost(editor.document.lineCount))
        }
        return listOf(ranges.first(), textRange(editor, furthest)).map {
            PendingEdit(it, Replacement.LINE_BREAK, mayContainCards = repetitions < 1)
        }
    }

    private fun textRange(editor: Editor, lines: LineRange): TextRange {
        val start = StatementUpDownMover.getLineStartSafeOffset(editor.document, lines.startLine)
        val end = StatementUpDownMover.getLineStartSafeOffset(editor.document, lines.endLine)
        return if (end > start) TextRange(start, editor.lineEnd(end - 1)) else TextRange(start, start)
    }

    /** Where the last of these edits ends. */
    private val List<PendingEdit>.end: Int get() = lastOrNull()?.range?.endOffset ?: 0

    /** Whether these edits remove everything around the current caret, so that it gets in front of what follows on them. */
    private fun List<PendingEdit>.reachBehind(editor: Editor): Boolean =
        editor.caretOffset < end && editor.selectionModel.selectionEnd <= end

    private fun changeAll(editor: Editor) =
        listOf(PendingEdit(TextRange(0, editor.document.textLength), Replacement.TEXT))

    private fun insertion(editor: Editor, replacement: Replacement): PendingEdit {
        val selection = editor.selectionModel
        val range = TextRange(selection.selectionStart, selection.selectionEnd)
        return PendingEdit(range, replacement, mayContainCards = selection.hasSelection())
    }

    /** Removes the selection if there is one, or else what [edit] returns for the offset of the caret. */
    private fun selectionOr(editor: Editor, edit: Editor.(offset: Int) -> List<PendingEdit>): List<PendingEdit> =
        if (editor.selectionModel.hasSelection()) listOf(insertion(editor, Replacement.NOTHING)) else editor.edit(editor.caretOffset)

    private fun Editor.removal(start: Int, end: Int): List<PendingEdit> {
        val range = TextRange(start.coerceAtLeast(0), end.coerceAtMost(document.textLength))
        return if (range.isEmpty) emptyList() else listOf(PendingEdit(range))
    }

    /** Whether Backspace in front of a correctly indented line joins it with the previous one. */
    private fun isAutoIndenting(editor: Editor): Boolean {
        val file = editor.project?.let { PsiDocumentManager.getInstance(it).getPsiFile(editor.document) } ?: return false
        val mode = CodeInsightSettings.getInstance().backspaceMode
        val override = LanguageBackspaceModeOverride.INSTANCE.forLanguage(file.language)
        return (override?.getBackspaceMode(file, mode) ?: mode) == SmartBackspaceMode.AUTOINDENT
    }

    private fun Editor.skipWhitespaceBackward(offset: Int): Int =
        CharArrayUtil.shiftBackward(document.charsSequence, offset - 1, WHITESPACE) + 1

    private val Editor.caretOffset: Int get() = caretModel.offset

    private fun Editor.lineStart(offset: Int): Int = DocumentUtil.getLineStartOffset(offset, document)

    private fun Editor.lineEnd(offset: Int): Int = DocumentUtil.getLineEndOffset(offset, document)
}
