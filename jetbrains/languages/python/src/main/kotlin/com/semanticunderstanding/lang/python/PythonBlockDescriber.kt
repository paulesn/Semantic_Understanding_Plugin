package com.semanticunderstanding.lang.python

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.util.elementType
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.psi.PyAssignmentStatement
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyCaseClause
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyComprehensionElement
import com.jetbrains.python.psi.PyComprehensionForComponent
import com.jetbrains.python.psi.PyDecoratable
import com.jetbrains.python.psi.PyDecorator
import com.jetbrains.python.psi.PyDecoratorList
import com.jetbrains.python.psi.PyDictCompExpression
import com.jetbrains.python.psi.PyDictLiteralExpression
import com.jetbrains.python.psi.PyElsePart
import com.jetbrains.python.psi.PyExceptPart
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyExpressionStatement
import com.jetbrains.python.psi.PyFinallyPart
import com.jetbrains.python.psi.PyForStatement
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyGeneratorExpression
import com.jetbrains.python.psi.PyIfStatement
import com.jetbrains.python.psi.PyLambdaExpression
import com.jetbrains.python.psi.PyListLiteralExpression
import com.jetbrains.python.psi.PyLoopStatement
import com.jetbrains.python.psi.PyMatchStatement
import com.jetbrains.python.psi.PyParenthesizedExpression
import com.jetbrains.python.psi.PyPrefixExpression
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PySetCompExpression
import com.jetbrains.python.psi.PyStatementList
import com.jetbrains.python.psi.PyStatementListContainer
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PySubscriptionExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyTryExceptStatement
import com.jetbrains.python.psi.PyTupleExpression
import com.jetbrains.python.psi.PyWhileStatement
import com.jetbrains.python.psi.PyWithStatement
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.ExtractedAnnotation
import com.semanticunderstanding.core.lang.SemanticBlockFactory.compactLabel
import com.semanticunderstanding.core.lang.SemanticBlockFactory.ellipsized

/**
 * What a Python construct contributes to its block, before lines and comments are attached.
 *
 * @property range Code covered by the block, starting at the first decorator of a declaration.
 * @property label Summary shown while the block has no description of its own.
 * @property ownsSuite Whether the block ends with an indented suite, and thus with the comments trailing it.
 * @property declaration Additional parts of functions and classes.
 */
internal class PythonBlockSpec(
    val kind: SemanticBlockKind,
    val label: String,
    val range: TextRange,
    val details: List<String> = emptyList(),
    val ownsSuite: Boolean = true,
    val declaration: PythonDeclaration? = null,
)

/**
 * Parts of a function or class that other blocks do not have.
 *
 * @property header Signature up to the colon, without decorators.
 * @property keywordOffset Start of the signature (`async`, `def`, or `class`).
 * @property colon Token ending the signature, or `null` in incomplete code.
 */
internal class PythonDeclaration(
    val name: String,
    val header: String,
    val keywordOffset: Int,
    val decorators: List<ExtractedAnnotation>,
    val colon: PsiElement?,
    val body: PyStatementList,
) {
    /**
     * The string literal documenting the declaration: the first statement of its body. Formatted strings and bytes
     * are ordinary expressions without that meaning.
     */
    val docstring: PyStringLiteralExpression?
        get() {
            val statement = body.statements.firstOrNull() as? PyExpressionStatement
            val literal = statement?.expression as? PyStringLiteralExpression ?: return null
            val element = literal.stringElements.singleOrNull() ?: return null
            return literal.takeUnless { element.isFormatted || element.isTemplate || element.isBytes }
        }
}

/** Decides which Python PSI elements are semantic blocks, and how they are categorized and labelled. */
internal object PythonBlockDescriber {

    private const val CONDITION_LENGTH = 40
    private const val GUARD_LENGTH = 24
    private const val LOOP_TARGET_LENGTH = 24
    private const val LOOP_SOURCE_LENGTH = 32
    private const val HEAD_LENGTH = 60
    private const val RESOURCE_LENGTH = 40
    private const val DECORATOR_LENGTH = 40
    private const val DECORATOR_FULL_LENGTH = 200
    private const val PARAMETERS_LENGTH = 32
    private const val CHAIN_BASE_LENGTH = 24
    private const val CHAIN_LENGTH = 60

    private const val MIN_CHAIN_LINES = 3
    private const val MIN_CHAIN_CALLS = 2
    private const val MIN_LITERAL_LINES = 5

    /** Describes [element], or returns `null` when it is not a block. Suites on a single line are included. */
    fun describe(element: PsiElement, document: Document): PythonBlockSpec? = when (element) {
        is PyFunction -> {
            val name = element.name
            val keyword = if (element.isAsync) "async def" else "def"
            name?.let { declaration(element, SemanticBlockKind.FUNCTION, "$keyword $it(...)", it) }
        }
        is PyClass -> element.name?.let { declaration(element, SemanticBlockKind.TYPE, "class $it", it) }
        // Its `elif` and `else` parts belong to the statement.
        is PyIfStatement -> controlFlow(element, "if ${label(unwrapped(element.ifPart.condition))}")
        is PyMatchStatement -> controlFlow(element, "match ${label(element.subject)}")
        is PyCaseClause -> {
            val guard = element.guardCondition?.let { " if ${label(it, GUARD_LENGTH)}" }.orEmpty()
            controlFlow(element, "case ${label(element.pattern)}$guard")
        }
        is PyForStatement -> {
            val target = label(element.forPart.target, LOOP_TARGET_LENGTH)
            val source = label(element.forPart.source, LOOP_SOURCE_LENGTH)
            suite(element, SemanticBlockKind.LOOP, "${if (element.isAsync) "async " else ""}for $target in $source")
        }
        is PyWhileStatement ->
            suite(element, SemanticBlockKind.LOOP, "while ${label(unwrapped(element.whilePart.condition))}")
        is PyElsePart -> when (element.parent) {
            is PyLoopStatement -> controlFlow(element, "else (no break)")
            is PyTryExceptStatement -> controlFlow(element, "else (no exception)")
            else -> null
        }
        is PyTryExceptStatement -> tryStatement(element)
        is PyExceptPart -> suite(element, SemanticBlockKind.ERROR, exceptHead(element))
        is PyFinallyPart -> suite(element, SemanticBlockKind.ERROR, "finally")
        is PyWithStatement -> withStatement(element)
        is PyComprehensionElement -> comprehension(element, document)
        is PyLambdaExpression -> lambda(element, document)
        is PyAssignmentStatement -> literalAssignment(element, document)
        is PyDecorator -> null // Technically a call, but part of the declaration below it
        is PyCallExpression, is PyReferenceExpression, is PySubscriptionExpression -> pipeline(element, document)
        else -> null
    }

    private fun <T> declaration(
        element: T,
        kind: SemanticBlockKind,
        label: String,
        name: String,
    ): PythonBlockSpec where T : PyDecoratable, T : PyStatementListContainer {
        val signature = element.allChildren
            .dropWhile { it is PyDecoratorList || !isCode(it) }
            .takeWhile { it.elementType != PyTokenTypes.COLON && it !is PyStatementList }
            .toList()
        return PythonBlockSpec(
            kind = kind,
            label = label,
            range = suiteRange(element),
            declaration = PythonDeclaration(
                name = name,
                header = signature.asSequence().codeText(),
                keywordOffset = signature.first().textRange.startOffset,
                decorators = element.decoratorList?.decorators.orEmpty().map(::badge).distinct(),
                colon = element.allChildren.firstOrNull { it.elementType == PyTokenTypes.COLON },
                body = element.statementList,
            ),
        )
    }

    private fun badge(decorator: PyDecorator): ExtractedAnnotation {
        val expression = decorator.expression
        val name = (expression as? PyCallExpression)?.callee ?: expression
        return ExtractedAnnotation(
            compact = "@${label(name, DECORATOR_LENGTH)}",
            full = ellipsized(decorator.codeText(), DECORATOR_FULL_LENGTH),
        )
    }

    private fun suiteRange(element: PsiElement) = TextRange(element.textRange.startOffset, element.codeEndOffset())

    private fun suite(
        element: PsiElement,
        kind: SemanticBlockKind,
        label: String,
        details: List<String> = emptyList(),
    ) = PythonBlockSpec(kind, label, suiteRange(element), details)

    private fun controlFlow(element: PsiElement, label: String) = suite(element, SemanticBlockKind.CONTROL_FLOW, label)

    private fun tryStatement(element: PyTryExceptStatement): PythonBlockSpec {
        val clauses = listOfNotNull(
            "try",
            "except".takeIf { element.exceptParts.isNotEmpty() },
            "finally".takeIf { element.finallyPart != null },
        )
        val caught = element.exceptParts.flatMap { part ->
            caughtTypes(part).ifEmpty { listOf("BaseException") } // What a bare `except:` amounts to
        }
        val details = if (caught.isEmpty()) emptyList() else listOf("Catches: ${caught.distinct().joinToString()}")
        return suite(element, SemanticBlockKind.ERROR, clauses.joinToString(" / "), details)
    }

    private fun caughtTypes(part: PyExceptPart): List<String> = when (val type = withoutParentheses(part.exceptClass)) {
        null -> emptyList()
        is PyTupleExpression -> type.elements.map { it.codeText() }
        else -> listOf(type.codeText())
    }

    private fun exceptHead(part: PyExceptPart): String {
        val types = caughtTypes(part).joinToString()
        val isTuple = part.exceptClass is PyParenthesizedExpression
        val head = listOfNotNull(
            if (part.isStar) "except*" else "except",
            (if (isTuple) "($types)" else types).ifEmpty { null },
            part.target?.let { "as ${it.codeText()}" },
        )
        return compactLabel(head.joinToString(" "), HEAD_LENGTH)
    }

    private fun withStatement(element: PyWithStatement): PythonBlockSpec {
        val keyword = if (element.isAsync) "async with" else "with"
        val items = element.withItems.toList()
        val managed = items.map { label(it.target ?: it.expression, RESOURCE_LENGTH) }
        return suite(
            element = element,
            kind = SemanticBlockKind.RESOURCE,
            label = "$keyword ${compactLabel(items.joinToString { it.codeText() }, HEAD_LENGTH)}",
            details = if (managed.isEmpty()) emptyList() else listOf("Manages: ${managed.joinToString()}"),
        )
    }

    private fun comprehension(element: PyComprehensionElement, document: Document): PythonBlockSpec? {
        // `sum(x for x in xs)`: the generator borrows the parentheses of the call, which is the more telling block.
        val call = (element as? PyGeneratorExpression)
            ?.takeIf { it.firstChild.elementType != PyTokenTypes.LPAR }
            ?.parent?.parent as? PyCallExpression
        if (!spansLines(call?.argumentList ?: element, 2, document)) return null

        val clauses = element.components.map { component ->
            if (component is PyComprehensionForComponent) {
                // The label continues behind clipped code, so it is marked.
                val target = component.getIteratorVariable<PyExpression>()?.codeText().orEmpty()
                val source = component.getIteratedList<PyExpression>()?.codeText().orEmpty()
                val head = "for ${ellipsized(target, LOOP_TARGET_LENGTH)} in ${ellipsized(source, LOOP_SOURCE_LENGTH)}"
                if (component.isAsync) "async $head" else head
            } else {
                "if …"
            }
        }
        val contents = clauses
            .filterIndexed { index, clause -> index == 0 || clause != clauses[index - 1] }
            .joinToString(" ")
        val label = when (element) {
            is PyDictCompExpression -> "{…: … $contents}"
            is PySetCompExpression -> "{… $contents}"
            is PyGeneratorExpression -> "${call?.let { label(it.callee) }.orEmpty()}(… $contents)"
            else -> "[… $contents]"
        }
        return expression(call ?: element, SemanticBlockKind.TRANSFORM, label)
    }

    private fun lambda(element: PyLambdaExpression, document: Document): PythonBlockSpec? {
        if (!spansLines(element, 2, document)) return null
        val parameters = compactLabel(element.parameterList.codeText(), PARAMETERS_LENGTH, fallback = "")
        return expression(element, SemanticBlockKind.CLOSURE, "${"lambda $parameters".trimEnd()}: …")
    }

    /** Large literals such as `CONFIG = {...}` or `urlpatterns = [...]`. */
    private fun literalAssignment(element: PyAssignmentStatement, document: Document): PythonBlockSpec? {
        val target = element.rawTargets.lastOrNull() as? PyTargetExpression ?: return null
        val literal = withoutParentheses(element.assignedValue) ?: return null
        val brackets = when (literal) {
            is PyDictLiteralExpression -> "{…}"
            is PyListLiteralExpression -> "[…]"
            else -> return null
        }
        if (!spansLines(literal, MIN_LITERAL_LINES, document)) return null
        return expression(element, SemanticBlockKind.DSL, "${label(target)} = $brackets")
    }

    /**
     * Describes a chain such as `df.query(..).groupby(..)["price"].mean()`. Only the outermost link of a chain is a
     * block; the remaining links are its receivers. A single call with wrapped arguments, as in
     * `logging.getLogger(__name__).info(...)`, is not a pipeline: its methods are called on different lines.
     */
    private fun pipeline(outermost: PyExpression, document: Document): PythonBlockSpec? {
        if (isReceiver(outermost) || !spansLines(outermost, MIN_CHAIN_LINES, document)) return null
        val links = ArrayDeque<String>()
        val callLines = mutableListOf<Int>()
        var receiver: PyExpression? = outermost
        while (true) {
            receiver = when (receiver) {
                is PyCallExpression -> {
                    val callee = receiver.callee
                    links.addFirst("()")
                    val method = (callee as? PyReferenceExpression)?.takeIf { it.isQualified }?.nameElement
                    if (method != null) callLines.add(document.getLineNumber(method.startOffset))
                    callee
                }
                is PyReferenceExpression -> {
                    if (!receiver.isQualified) break
                    links.addFirst(".${receiver.referencedName.orEmpty()}")
                    receiver.qualifier
                }
                is PySubscriptionExpression -> {
                    links.addFirst("[…]")
                    receiver.operand
                }
                else -> break
            }
        }
        if (callLines.size < MIN_CHAIN_CALLS || callLines.distinct().size < 2) return null
        // Clipping `(await session.execute(query))` in the middle would leave its parentheses open.
        val base = receiver?.codeText()?.takeIf { it.length <= CHAIN_BASE_LENGTH } ?: "(…)"
        val label = compactLabel(base + links.joinToString(""), CHAIN_LENGTH)
        return expression(outermost, SemanticBlockKind.TRANSFORM, label)
    }

    /** Whether a call, attribute access, or subscription of [expression] continues the chain. */
    private fun isReceiver(expression: PyExpression): Boolean = when (val parent = expression.parent) {
        is PyDecorator -> true
        is PyCallExpression -> parent.callee === expression
        is PyReferenceExpression -> true
        is PySubscriptionExpression -> parent.operand === expression
        else -> false
    }

    /** Describes an expression together with the parentheses it is wrapped in to span several lines. */
    private fun expression(element: PsiElement, kind: SemanticBlockKind, label: String): PythonBlockSpec {
        var outermost = element
        while (outermost.parent.let { it is PyParenthesizedExpression || isAwait(it) }) outermost = outermost.parent
        return PythonBlockSpec(kind, label, outermost.textRange, ownsSuite = false)
    }

    /** Conditions are parenthesized to wrap them over several lines; a tuple needs its parentheses. */
    private fun unwrapped(condition: PyExpression?): PyExpression? =
        withoutParentheses(condition).takeUnless { it is PyTupleExpression } ?: condition

    private fun withoutParentheses(expression: PyExpression?): PyExpression? {
        var inner = expression
        while (inner is PyParenthesizedExpression) inner = inner.containedExpression
        return inner
    }

    private fun spansLines(element: PsiElement, minLines: Int, document: Document): Boolean {
        val range = element.textRange
        return document.getLineNumber(range.endOffset) - document.getLineNumber(range.startOffset) + 1 >= minLines
    }

    private fun label(element: PsiElement?, maxLength: Int = CONDITION_LENGTH): String =
        compactLabel(element?.codeText(), maxLength)
}

/** Whether [element] is an `await` expression, which the PSI treats like other prefix operators. */
internal fun isAwait(element: PsiElement?): Boolean =
    element is PyPrefixExpression && element.operator == PyTokenTypes.AWAIT_KEYWORD
