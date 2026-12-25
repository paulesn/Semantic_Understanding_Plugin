package com.semanticunderstanding.lang.rust

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNameIdentifierOwner
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.SemanticBlockFactory.compactLabel
import org.rust.lang.core.psi.RsBlockExpr
import org.rust.lang.core.psi.RsCallExpr
import org.rust.lang.core.psi.RsElseBranch
import org.rust.lang.core.psi.RsEnumItem
import org.rust.lang.core.psi.RsExpr
import org.rust.lang.core.psi.RsFieldLookupExpr
import org.rust.lang.core.psi.RsForExpr
import org.rust.lang.core.psi.RsForeignModItem
import org.rust.lang.core.psi.RsFunction
import org.rust.lang.core.psi.RsIfExpr
import org.rust.lang.core.psi.RsImplItem
import org.rust.lang.core.psi.RsLambdaExpr
import org.rust.lang.core.psi.RsLetDecl
import org.rust.lang.core.psi.RsLoopExpr
import org.rust.lang.core.psi.RsMacro
import org.rust.lang.core.psi.RsMatchArm
import org.rust.lang.core.psi.RsMatchExpr
import org.rust.lang.core.psi.RsMethodCallExpr
import org.rust.lang.core.psi.RsModItem
import org.rust.lang.core.psi.RsStructItem
import org.rust.lang.core.psi.RsTraitItem
import org.rust.lang.core.psi.RsTryExpr
import org.rust.lang.core.psi.RsTypeAlias
import org.rust.lang.core.psi.RsWhileExpr
import org.rust.lang.core.psi.ext.RsDotExpr
import org.rust.lang.core.psi.ext.RsLabeledExpression
import org.rust.lang.core.psi.ext.block
import org.rust.lang.core.psi.ext.isAsync
import org.rust.lang.core.psi.ext.isUnsafe
import org.rust.lang.core.psi.ext.macroBody

/**
 * What a Rust construct contributes to its block, before position, comments, and attributes are attached.
 *
 * @property label Summary shown while the block has no description of its own.
 * @property bodyStart Offset where a declaration's signature ends, or `null` for blocks without a header.
 * @property bodyOpening Offset of the bracket opening the body of an expression. A block that cannot be described from
 *   above is described on the line after it.
 * @property minCodeLines Lines the code itself must span, not counting leading docs and attributes.
 */
internal data class RustBlockSpec(
    val kind: SemanticBlockKind,
    val label: String,
    val template: CommentTemplate = CommentTemplate.LINE_COMMENT,
    val bodyStart: Int? = null,
    val symbolName: String? = null,
    val bodyOpening: Int? = null,
    val minCodeLines: Int = 2,
)

/** Decides which Rust PSI elements are semantic blocks, and how they are categorized and labelled. */
internal object RustBlockDescriber {

    private const val CONDITION_LENGTH = 40
    private const val GUARD_LENGTH = 24
    private const val LOOP_PATTERN_LENGTH = 24
    private const val LOOP_SOURCE_LENGTH = 32
    private const val CLOSURE_HEAD_LENGTH = 36
    private const val TYPE_LENGTH = 40
    private const val CHAIN_BASE_LENGTH = 24
    private const val CHAIN_LENGTH = 60

    private const val MIN_CHAIN_LINES = 3
    private const val MIN_CHAIN_CALLS = 2

    /** Calls that tell an iterator/stream pipeline from other fluent APIs such as builders. */
    private val PIPELINE_CALLS = setOf(
        "iter", "iter_mut", "into_iter", "par_iter", "par_iter_mut", "into_par_iter", "drain",
        "chars", "bytes", "lines", "keys", "values",
        "map", "filter", "filter_map", "flat_map", "flatten", "fold", "try_fold", "scan", "zip", "enumerate",
        "for_each", "try_for_each", "collect",
    )

    /** Describes [element], or returns `null` when it is not a block. */
    fun describe(element: PsiElement, document: Document): RustBlockSpec? = when (element) {
        is RsFunction ->
            declaration(element, SemanticBlockKind.FUNCTION, "fn ${nameOf(element)}(...)", body = element.block)
        is RsStructItem -> {
            val keyword = if (element.struct != null) "struct" else "union"
            type(element, keyword, body = element.blockFields ?: element.tupleFields)
        }
        is RsEnumItem -> type(element, "enum", body = element.enumBody)
        is RsTraitItem -> type(element, "trait", body = element.members)
        is RsTypeAlias -> type(element, "type", body = element.eq)
        is RsModItem -> type(element, "mod", body = element.lbrace)
        is RsMacro -> type(element, "macro_rules!", body = element.macroBody)
        is RsForeignModItem ->
            // rustc warns about `///` on extern blocks, so descriptions are written as plain comments.
            declaration(element, SemanticBlockKind.TYPE, compactLabel(element.externAbi.text, TYPE_LENGTH), element.lbrace)
                ?.copy(template = CommentTemplate.LINE_COMMENT)
        is RsImplItem -> {
            val target = compactLabel(element.typeReference?.text, TYPE_LENGTH, fallback = "<type>")
            val traitPrefix = element.traitRef?.let { "${compactLabel(it.text, TYPE_LENGTH)} for " }.orEmpty()
            declaration(element, SemanticBlockKind.IMPL, "impl $traitPrefix$target", body = element.members)
                ?.copy(symbolName = element.typeReference?.text?.substringBefore('<')?.trim())
        }
        is RsMatchExpr -> controlFlow(
            "match ${compactLabel(element.scrutinee?.text, CONDITION_LENGTH)}",
            element.matchBody,
        )
        is RsMatchArm -> {
            val guard = element.matchArmGuard?.let { " ${compactLabel(it.text, GUARD_LENGTH)}" }.orEmpty()
            controlFlow("${compactLabel(element.pat.text, CONDITION_LENGTH)}$guard => ...")
        }
        is RsIfExpr ->
            // The outermost `if` block covers its whole `else if` chain.
            if (element.parent is RsElseBranch) {
                null
            } else {
                controlFlow("if ${compactLabel(element.condition?.text, CONDITION_LENGTH)}", element.block)
            }
        is RsLetDecl -> letElse(element, document)
        is RsLoopExpr -> loop(element, "loop")
        is RsWhileExpr -> loop(element, "while ${compactLabel(element.condition?.text, CONDITION_LENGTH)}")
        is RsForExpr -> {
            val pattern = compactLabel(element.pat?.text, LOOP_PATTERN_LENGTH, fallback = "_")
            loop(element, "for $pattern in ${compactLabel(element.expr?.text, LOOP_SOURCE_LENGTH)}")
        }
        is RsLambdaExpr -> closure(element, document)
        is RsBlockExpr -> modifiedBlock(element)
        is RsMethodCallExpr, is RsFieldLookupExpr, is RsTryExpr -> pipeline(element)
        else -> null
    }

    private fun type(element: PsiNameIdentifierOwner, keyword: String, body: PsiElement?): RustBlockSpec? =
        declaration(element, SemanticBlockKind.TYPE, "$keyword ${nameOf(element)}", body)

    private fun declaration(
        element: PsiElement,
        kind: SemanticBlockKind,
        label: String,
        body: PsiElement?,
    ): RustBlockSpec? {
        if (body == null) return null
        return RustBlockSpec(
            kind = kind,
            label = label,
            template = CommentTemplate.DOC_COMMENT,
            bodyStart = body.textRange.startOffset,
            symbolName = (element as? PsiNameIdentifierOwner)?.let(::identifierOf)?.text,
            // A documented one-line item still has a description worth showing and checking for staleness.
            minCodeLines = if (element.children.any(::isOuterDoc)) 1 else 2,
        )
    }

    private fun controlFlow(label: String, body: PsiElement? = null) =
        RustBlockSpec(SemanticBlockKind.CONTROL_FLOW, label, bodyOpening = body?.textRange?.startOffset)

    private fun loop(element: RsLabeledExpression, head: String): RustBlockSpec {
        val label = element.labelDecl?.let { "${it.text} " }.orEmpty()
        return RustBlockSpec(SemanticBlockKind.LOOP, label + head, bodyOpening = element.block?.textRange?.startOffset)
    }

    private fun letElse(element: RsLetDecl, document: Document): RustBlockSpec? {
        val elseBranch = element.letElseBranch ?: return null
        val pattern = element.pat ?: return null
        if ('\n' !in elseBranch.text) return null
        val binding = document.getText(TextRange(pattern.textRange.startOffset, elseBranch.textRange.startOffset))
        return controlFlow("let ${compactLabel(binding, CONDITION_LENGTH)} else", elseBranch.block)
    }

    private fun closure(element: RsLambdaExpr, document: Document): RustBlockSpec? {
        val body = element.expr as? RsBlockExpr ?: return null
        val head = document.getText(TextRange(codeStartOffset(element), body.block.textRange.startOffset))
        return RustBlockSpec(
            kind = if (element.isAsync || body.isAsync) SemanticBlockKind.ASYNC else SemanticBlockKind.CLOSURE,
            label = "${compactLabel(head, CLOSURE_HEAD_LENGTH)} { ... }",
            bodyOpening = body.block.textRange.startOffset,
        )
    }

    private fun modifiedBlock(element: RsBlockExpr): RustBlockSpec? = when {
        element.isAsync -> RustBlockSpec(
            kind = SemanticBlockKind.ASYNC,
            label = if (element.move != null) "async move" else "async",
            bodyOpening = element.block.textRange.startOffset,
        )
        element.isUnsafe -> controlFlow("unsafe", element.block)
        else -> null
    }

    /**
     * Describes a chain such as `items.iter().filter(..).map(..).collect()?`. Only the outermost link of a
     * chain is a block; the remaining links are its receivers.
     */
    private fun pipeline(outermost: RsExpr): RustBlockSpec? {
        if (outermost.parent is RsDotExpr || outermost.parent is RsTryExpr) return null
        val links = ArrayDeque<String>()
        val calls = mutableListOf<String>()
        var receiver: RsExpr? = outermost
        while (true) {
            receiver = when (receiver) {
                is RsMethodCallExpr -> {
                    val name = receiver.methodCall.identifier.text
                    calls.add(name)
                    links.addFirst(".$name()")
                    receiver.receiver
                }
                is RsFieldLookupExpr -> {
                    links.addFirst(".${receiver.fieldLookup.text}")
                    receiver.receiver
                }
                is RsTryExpr -> {
                    links.addFirst("?")
                    receiver.expr
                }
                else -> break
            }
        }
        if (calls.size < MIN_CHAIN_CALLS || calls.none { it in PIPELINE_CALLS }) return null

        val base = if (receiver is RsCallExpr) {
            "${compactLabel(receiver.expr.text, CHAIN_BASE_LENGTH)}()"
        } else {
            compactLabel(receiver?.text, CHAIN_BASE_LENGTH)
        }
        return RustBlockSpec(
            kind = SemanticBlockKind.TRANSFORM,
            label = compactLabel(base + links.joinToString(""), CHAIN_LENGTH),
            minCodeLines = MIN_CHAIN_LINES,
        )
    }

    private fun nameOf(element: PsiNameIdentifierOwner): String = identifierOf(element)?.text ?: "<anonymous>"

    /** The name in the declaration. The Rust plugin names a `#[proc_macro_derive(Name)]` function after its macro. */
    private fun identifierOf(element: PsiNameIdentifierOwner): PsiElement? =
        if (element is RsFunction) element.identifier else element.nameIdentifier
}
