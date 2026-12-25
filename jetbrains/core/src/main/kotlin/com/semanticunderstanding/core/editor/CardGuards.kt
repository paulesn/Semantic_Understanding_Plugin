package com.semanticunderstanding.core.editor

import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.ide.PasteProvider
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.DocCommandGroupId
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil
import com.semanticunderstanding.core.editor.EditPredictions as Edits

/** Returns what a key is going to change for the current caret, given the same for the carets in front of it. */
private typealias EditPrediction = (editor: Editor, previous: List<PendingEdit>) -> List<PendingEdit>

/**
 * Runs before an editor action that changes text. If the action would remove or change code hidden by a card, the card is
 * expanded instead, so that the user sees what pressing the key again is going to do.
 *
 * The platform does not expect much behind a fold region that cannot be expanded: some of its actions delete the region
 * like a single character, others edit the hidden lines without any visible effect. Each action that changes text at the
 * caret therefore needs a guard in `plugin.xml`.
 */
internal abstract class CardGuard(
    private val original: EditorActionHandler,
    private val predict: EditPrediction,
) : EditorActionHandler() {

    constructor(original: EditorActionHandler, predict: (Editor) -> List<PendingEdit>) :
        this(original, { editor, _ -> predict(editor) })

    @Suppress("OVERRIDE_DEPRECATION")
    override fun isEnabled(editor: Editor, dataContext: DataContext?): Boolean = original.isEnabled(editor, null, dataContext)

    /** Handlers running for each caret decide themselves which ones to skip, so the caret given here does not matter. */
    override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext?): Boolean =
        original.runForAllCarets() || original.isEnabled(editor, caret, dataContext)

    override fun executeInCommand(editor: Editor, dataContext: DataContext?): Boolean = original.executeInCommand(editor, dataContext)

    override fun getCommandGroupId(editor: Editor): DocCommandGroupId = original.getCommandGroupId(editor)

    override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext?) {
        if (!original.isEnabled(editor, caret, dataContext)) return
        if (!expandEndangeredCards(editor, caret, predict)) original.execute(editor, caret, dataContext)
    }
}

/**
 * Returns the cards hiding code that an edit returned by [predict] would damage.
 *
 * @param caret The current caret if the edit is only about that one, or `null` for all carets.
 */
private fun endangeredCards(editor: Editor, caret: Caret?, predict: EditPrediction): List<CustomFoldRegion> {
    val host = InjectedLanguageEditorUtil.getTopLevelEditor(editor)
    val cards = SemanticFoldingController.visibleCards(host)
    if (cards.isEmpty()) return emptyList()
    val edits = mutableListOf<PendingEdit>()
    if (caret != null) edits += predict(host, edits) else host.caretModel.runForEachCaret { edits += predict(host, edits) }
    edits += PendingEdit.combine(edits)
    return cards.filter { card -> edits.any { it.damages(card.textRange, host.document) } }
}

/** Expands all [endangeredCards]. Returns whether there are any. */
private fun expandEndangeredCards(editor: Editor, caret: Caret?, predict: EditPrediction): Boolean {
    val endangered = endangeredCards(editor, caret, predict)
    if (endangered.isEmpty()) return false
    SemanticFoldingController.expandRegions(InjectedLanguageEditorUtil.getTopLevelEditor(editor), endangered)
    return true
}

internal class BackspaceGuard(original: EditorActionHandler) : CardGuard(original, Edits::backspace)

internal class HungryBackspaceGuard(original: EditorActionHandler) : CardGuard(original, Edits::hungryBackspace)

internal class DeleteToWordStartGuard(original: EditorActionHandler) : CardGuard(original, Edits::deleteToWordStart)

internal class KillToWordStartGuard(original: EditorActionHandler) : CardGuard(original, Edits::killToWordStart)

internal class DeleteToLineStartGuard(original: EditorActionHandler) : CardGuard(original, Edits::deleteToLineStart)

internal class CutLineBackwardGuard(original: EditorActionHandler) : CardGuard(original, Edits::cutLineBackward)

internal class DeleteGuard(original: EditorActionHandler) : CardGuard(original, Edits::delete)

internal class DeleteToWordEndGuard(original: EditorActionHandler) : CardGuard(original, Edits::deleteToWordEnd)

internal class KillToWordEndGuard(original: EditorActionHandler) : CardGuard(original, Edits::killToWordEnd)

internal class DeleteToLineEndGuard(original: EditorActionHandler) : CardGuard(original, Edits::deleteToLineEnd)

internal class CutLineEndGuard(original: EditorActionHandler) : CardGuard(original, Edits::cutLineEnd)

internal class CutGuard(original: EditorActionHandler) : CardGuard(original, Edits::cut)

internal class InsertTextGuard(original: EditorActionHandler) : CardGuard(original, Edits::insertText)

internal class PasteGuard(original: EditorActionHandler) : CardGuard(original, Edits::paste)

internal class TabGuard(original: EditorActionHandler) : CardGuard(original, Edits::tab)

internal class EnterGuard(original: EditorActionHandler) : CardGuard(original, Edits::enter)

internal class StartNewLineBeforeGuard(original: EditorActionHandler) : CardGuard(original, Edits::startNewLineBefore)

internal class ChangeLinesGuard(original: EditorActionHandler) : CardGuard(original, Edits::changeLines)

internal class ChangeSelectedLinesOrAllGuard(original: EditorActionHandler) : CardGuard(original, Edits::changeSelectedLinesOrAll)

internal class ToggleCaseGuard(original: EditorActionHandler) : CardGuard(original, Edits::toggleCase)

internal class TransposeGuard(original: EditorActionHandler) : CardGuard(original, Edits::transpose)

internal class JoinLinesGuard(original: EditorActionHandler) : CardGuard(original, Edits::joinLines)

internal class MoveLineUpGuard(original: EditorActionHandler) : CardGuard(original, Edits::moveLineUp)

internal class MoveLineDownGuard(original: EditorActionHandler) : CardGuard(original, Edits::moveLineDown)

internal class MoveStatementUpGuard(original: EditorActionHandler) : CardGuard(original, Edits::moveStatementUp)

internal class MoveStatementDownGuard(original: EditorActionHandler) : CardGuard(original, Edits::moveStatementDown)

/**
 * Does the same as [PasteGuard] where that is never asked: the Jupyter plugin puts a copy of the platform's handler in
 * front of all others, which pastes by itself unless there are several carets, but still offers the text to these providers.
 */
internal class CardPasteProvider : PasteProvider {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun isPastePossible(dataContext: DataContext): Boolean = true

    /**
     * Unlike actions, dropping text with the mouse is a command without a [DocCommandGroupId]. The editor removes text that
     * was moved from its old place in any case, so it must not be kept from arriving here.
     */
    override fun isPasteEnabled(dataContext: DataContext): Boolean {
        val editor = CommonDataKeys.EDITOR.getData(dataContext) ?: return false
        val isAction = CommandProcessor.getInstance().currentCommandGroupId is DocCommandGroupId
        return isAction && endangeredCards(editor, caret = null) { host, _ -> Edits.paste(host) }.isNotEmpty()
    }

    override fun performPaste(dataContext: DataContext) {
        val editor = CommonDataKeys.EDITOR.getData(dataContext) ?: return
        expandEndangeredCards(editor, caret = null) { host, _ -> Edits.paste(host) }
    }
}

/** Does for typed characters what [CardGuard] does for actions. */
internal class CardTypingGuard : TypedHandlerDelegate() {

    override fun newTypingStarted(c: Char, editor: Editor, context: DataContext) {
        val isIgnored = expandEndangeredCards(editor, caret = null) { host, _ -> Edits.insertText(host) }
        editor.putUserData(IS_IGNORED, isIgnored)
        if (isIgnored && editor is EditorEx && !editor.isInsertMode) {
            // While overwriting, the platform does not let anybody stop a character
            editor.isInsertMode = true
            ApplicationManager.getApplication().invokeLater { if (!editor.isDisposed) editor.isInsertMode = false }
        }
    }

    override fun checkAutoPopup(charTyped: Char, project: Project, editor: Editor, file: PsiFile): Result = stopIfIgnored(editor)

    override fun beforeSelectionRemoved(c: Char, project: Project, editor: Editor, file: PsiFile): Result = stopIfIgnored(editor)

    private fun stopIfIgnored(editor: Editor): Result {
        val isIgnored = InjectedLanguageEditorUtil.getTopLevelEditor(editor).getUserData(IS_IGNORED) == true
        return if (isIgnored) Result.STOP else Result.CONTINUE
    }

    private companion object {
        /** Whether the character being typed only expanded a card. */
        val IS_IGNORED: Key<Boolean> = Key.create("semantic.understanding.typing.ignored")
    }
}
