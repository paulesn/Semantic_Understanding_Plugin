package com.semanticunderstanding.lang.rust

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import org.rust.lang.core.psi.RsExpr
import org.rust.lang.core.psi.RsMacroArgument
import org.rust.lang.core.psi.RsMacroCall
import org.rust.lang.core.psi.RsPsiFactory

/**
 * Visits Rust PSI including the arguments of well-known macros that the Rust plugin leaves as raw tokens.
 *
 * It parses the expressions in `assert_eq!(a, b)`, but neither those in `assert_eq!(a, b,)`, which is how rustfmt wraps
 * the call, nor those in `dbg!(a, b)`. They are parsed separately here.
 */
internal object RustPsiWalker {

    /** Standard macros whose arguments are ordinary expressions, as opposed to tokens of unknown meaning. */
    private val EXPRESSION_MACROS = setOf(
        "assert", "assert_eq", "assert_ne", "debug_assert", "debug_assert_eq", "debug_assert_ne",
        "format", "format_args", "write", "writeln", "print", "println", "eprint", "eprintln",
        "panic", "todo", "unimplemented", "unreachable", "dbg", "vec",
    )

    /** Makes the arguments, which follow it at some distance, a statement in a function. */
    private const val FUNCTION_START = "fn f(){"

    /**
     * Calls [process] with each element of [psiFile] in pre-order. Elements may belong to another file, but their offsets
     * and texts are those in [psiFile].
     */
    fun processElements(psiFile: PsiFile, process: (PsiElement) -> Unit) = processElements(psiFile as PsiElement, process)

    private fun processElements(root: PsiElement, process: (PsiElement) -> Unit) {
        val arguments by lazy(LazyThreadSafetyMode.NONE) { parseArguments(root) }
        PsiTreeUtil.processElements(root) { element ->
            process(element)
            // Its arguments may contain further calls that are not parsed
            rawArgumentOf(element)?.let { arguments[it.textRange.startOffset] }?.let { processElements(it, process) }
            true
        }
    }

    private fun rawArgumentOf(element: PsiElement): RsMacroArgument? =
        (element as? RsMacroCall)?.takeIf { it.path.referenceName in EXPRESSION_MACROS }?.macroArgument
            // The closing bracket may be missing while typing
            ?.takeIf { (it.rparen ?: it.rbrack ?: it.rbrace) != null }

    /** The unparsed arguments in [root] by offset, as tuples in a file with nothing else at the same offsets. */
    private fun parseArguments(root: PsiElement): Map<Int, RsExpr> {
        val ranges = PsiTreeUtil.findChildrenOfType(root, RsMacroCall::class.java)
            .mapNotNull { rawArgumentOf(it)?.textRange }
            .filter { it.startOffset >= FUNCTION_START.length }
        val source = root.containingFile.text
        val text = StringBuilder(FUNCTION_START)
        for (range in ranges) {
            text.append(" ".repeat(range.startOffset - text.length))
            text.append('(').append(source, range.startOffset + 1, range.endOffset - 1).append(");")
        }
        val file = RsPsiFactory(root.project, false, false).createFile(text.append('}'))
        return ranges.mapNotNull { range ->
            val expression = PsiTreeUtil.findElementOfClassAtRange(file, range.startOffset, range.endOffset, RsExpr::class.java)
            // Arguments that are no expressions after all have to be left alone
            expression?.takeUnless(PsiTreeUtil::hasErrorElements)?.let { range.startOffset to it }
        }.toMap()
    }
}
