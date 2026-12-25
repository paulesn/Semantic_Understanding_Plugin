package com.semanticunderstanding.lang.kotlin

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.exits.ExitPointKind
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBreakExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtContinueExpression
import org.jetbrains.kotlin.psi.KtFinallySection
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThrowExpression

/**
 * Finds the constructs that leave or suspend the surrounding control flow in Kotlin code: `return`, `throw`,
 * `break`, `continue` (with labels), Elvis exits, `error(...)`/`TODO()`, `finally`, awaited deferreds, and
 * values emitted from `sequence`/`flow` builders.
 */
object KotlinExitPointFinder {

    /** Builders whose lambda hands out values one at a time, making `yield`/`emit`/`send` suspension points. */
    private val GENERATOR_BUILDERS =
        setOf("sequence", "iterator", "flow", "channelFlow", "callbackFlow", "produce")

    private val EMITTING_CALLS = setOf("yield", "yieldAll", "emit", "emitAll", "send")

    /**
     * Returns the exit and suspension points of [psiFile] ordered by offset.
     */
    fun find(psiFile: PsiFile, document: Document): List<ExitPoint> {
        val exits = mutableListOf<ExitPoint>()

        fun add(kind: ExitPointKind, offset: Int, startOffset: Int, endOffset: Int) {
            val source = document.charsSequence.subSequence(startOffset, endOffset).toString()
            exits.add(ExitPoint(document.getLineNumber(offset), offset, kind, ExitPoint.labelOf(source)))
        }

        PsiTreeUtil.processElements(psiFile) { element ->
            if (element is KtFinallySection) {
                val offset = element.textRange.startOffset
                add(ExitPointKind.FINALLY, offset, offset, offset + KtTokens.FINALLY_KEYWORD.value.length)
            }
            val jump = jumpKind(element)
            if (jump != null) {
                // `x ?: return` reads as one exit, so it is marked at the operator rather than at the jump.
                val start = elvisOperatorBefore(element)?.textRange?.startOffset ?: element.textRange.startOffset
                add(jump, start, start, element.textRange.endOffset)
            } else if (element is KtCallExpression) {
                suspensionKind(element)?.let { kind ->
                    val labelStart = suspensionLabelStart(element, document)
                    add(kind, element.textRange.startOffset, labelStart, element.textRange.endOffset)
                }
            }
            true
        }
        return exits.sortedBy { it.offset }
    }

    private fun jumpKind(element: PsiElement): ExitPointKind? = when (element) {
        is KtReturnExpression -> ExitPointKind.RETURN
        is KtThrowExpression -> ExitPointKind.THROW
        is KtBreakExpression -> ExitPointKind.BREAK
        is KtContinueExpression -> ExitPointKind.CONTINUE
        is KtCallExpression -> if (isThrowingCall(element)) ExitPointKind.THROW else null
        else -> null
    }

    /** `error("...")` and `TODO()` always throw; `check`/`require` only might, so they are not exits. */
    private fun isThrowingCall(call: KtCallExpression): Boolean {
        if (call.qualifiedExpression() != null || call.lambdaArguments.isNotEmpty()) return false
        val argumentCount = call.valueArgumentList?.arguments?.size ?: return false
        return when (call.calleeName()) {
            "error" -> argumentCount == 1
            "TODO" -> argumentCount <= 1
            else -> false
        }
    }

    private fun elvisOperatorBefore(element: PsiElement): PsiElement? {
        val binary = element.parent as? KtBinaryExpression ?: return null
        return binary.operationReference.takeIf { binary.operationToken == KtTokens.ELVIS && binary.right === element }
    }

    private fun suspensionKind(call: KtCallExpression): ExitPointKind? {
        val hasReceiver = call.qualifiedExpression() != null
        val hasArguments = !call.valueArgumentList?.arguments.isNullOrEmpty()
        return when (val name = call.calleeName()) {
            "await" -> ExitPointKind.AWAIT.takeIf { hasReceiver }
            "awaitAll" -> ExitPointKind.AWAIT.takeIf { hasReceiver || hasArguments }
            "delay" -> ExitPointKind.AWAIT.takeIf { !hasReceiver && hasArguments }
            in EMITTING_CALLS -> ExitPointKind.YIELD.takeIf {
                !hasReceiver && hasArguments && isInsideGenerator(call)
            }
            else -> null
        }
    }

    /** Includes the receiver in the label unless it starts on an earlier line, as in long call chains. */
    private fun suspensionLabelStart(call: KtCallExpression, document: Document): Int {
        val callStart = call.textRange.startOffset
        val chainStart = call.qualifiedExpression()?.textRange?.startOffset ?: return callStart
        return if (document.getLineNumber(chainStart) == document.getLineNumber(callStart)) chainStart else callStart
    }

    private fun isInsideGenerator(call: KtCallExpression): Boolean {
        var element: PsiElement? = call.parent
        while (element != null && element !is KtNamedFunction && element !is KtClassOrObject) {
            if (element is KtLambdaExpression && element.trailingLambdaOwner()?.calleeName() in GENERATOR_BUILDERS) {
                return true
            }
            element = element.parent
        }
        return false
    }
}
