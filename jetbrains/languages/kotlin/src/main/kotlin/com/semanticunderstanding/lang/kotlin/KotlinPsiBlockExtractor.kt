package com.semanticunderstanding.lang.kotlin

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.SemanticBlockFactory.compactLabel
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotation
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassInitializer
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtDoWhileExpression
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFinallySection
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.KtWhileExpression

/**
 * Extracts foldable semantic blocks from Kotlin PSI: declarations (functions, constructors, types, `init`,
 * lazy delegates, property accessors), control flow, `try`/`catch`/`finally`, loops, object literals, lambdas, and
 * calls with a multi-line trailing lambda (see [KotlinCallCards]).
 *
 * Works on syntax only, without resolving symbols, so it behaves identically in K1 and K2 mode and in scripts.
 */
object KotlinPsiBlockExtractor {

    /**
     * Extracts multi-line Kotlin PSI blocks from [psiFile] using line offsets from [document], ordered by start
     * line with enclosing blocks first.
     */
    fun extract(psiFile: PsiFile, document: Document): List<SemanticBlock> {
        if (document.lineCount == 0) return emptyList()
        val collector = KotlinBlockCollector(document)
        PsiTreeUtil.processElements(psiFile) { element ->
            visit(element, collector)
            true
        }
        return collector.result()
    }

    private fun visit(element: PsiElement, collector: KotlinBlockCollector) {
        when (element) {
            is KtNamedFunction -> visitFunction(element, collector)
            is KtSecondaryConstructor -> element.bodyBlockExpression?.let { body ->
                collector.addDeclaration(
                    element = element,
                    kind = SemanticBlockKind.FUNCTION,
                    fallbackSummary = "constructor(...)",
                    header = headerOf(element, body.textRange.startOffset),
                    symbolName = "constructor",
                )
            }
            is KtClass -> visitClass(element, collector)
            is KtObjectDeclaration -> visitObject(element, collector)
            is KtClassInitializer -> collector.addDeclaration(
                element = element,
                kind = SemanticBlockKind.IMPL,
                fallbackSummary = "init",
                header = "init",
                symbolName = "init",
                template = CommentTemplate.LINE_COMMENT,
            )
            is KtTypeAlias -> collector.addDeclaration(
                element = element,
                kind = SemanticBlockKind.TYPE,
                fallbackSummary = "typealias ${element.name ?: "<alias>"}",
                header = headerOf(element, element.textRange.endOffset),
                symbolName = element.name,
            )
            is KtProperty -> visitProperty(element, collector)
            is KtWhenExpression -> {
                val subject = element.subjectVariable ?: element.subjectExpression
                val label = if (subject == null) "when" else "when (${compactLabel(subject.text, 40)})"
                collector.addExpression(element, SemanticBlockKind.CONTROL_FLOW, label)
            }
            is KtWhenEntry -> collector.addExpression(
                element, SemanticBlockKind.CONTROL_FLOW, compactLabel(conditionsOf(element), 40) + " -> ...",
            )
            is KtIfExpression -> {
                // An `else if` branch belongs to the outermost `if`, which already spans the whole chain.
                val outer = element.parent?.parent as? KtIfExpression
                if (outer?.`else` !== element) {
                    val label = "if (${compactLabel(element.condition?.text, 40)})"
                    collector.addExpression(element, SemanticBlockKind.CONTROL_FLOW, label, braceOf(element.then))
                }
            }
            is KtTryExpression -> visitTry(element, collector)
            is KtCatchClause -> {
                val parameter = compactLabel(element.catchParameter?.text, 40)
                collector.addExpression(element, SemanticBlockKind.ERROR, "catch ($parameter)", braceOf(element.catchBody))
            }
            is KtFinallySection -> collector.addExpression(
                element, SemanticBlockKind.ERROR, "finally", braceOf(element.finalExpression),
            )
            is KtForExpression -> {
                val variable = compactLabel(element.loopParameter?.text, 24, fallback = "_")
                val range = compactLabel(element.loopRange?.text, 32)
                collector.addExpression(
                    element, SemanticBlockKind.LOOP, "for ($variable in $range)", braceOf(element.body),
                )
            }
            is KtWhileExpression -> {
                val label = "while (${compactLabel(element.condition?.text, 40)})"
                collector.addExpression(element, SemanticBlockKind.LOOP, label, braceOf(element.body))
            }
            is KtDoWhileExpression -> {
                val label = "do ... while (${compactLabel(element.condition?.text, 40)})"
                collector.addExpression(element, SemanticBlockKind.LOOP, label, braceOf(element.body))
            }
            is KtBinaryExpression -> KotlinCallCards.ofElvis(element)?.let { collector.addCard(element, it) }
            is KtQualifiedExpression ->
                KotlinCallCards.ofChain(element, collector.document)?.let { collector.addCard(element, it) }
            is KtCallExpression -> if (element.hasMultiLineTrailingLambda()) {
                val lambda = element.lambdaArguments.first().getLambdaExpression()
                collector.addCard(element, KotlinCallCards.ofCall(element, collector.document), openingOf(lambda))
            }
            is KtLambdaExpression -> if (element.trailingLambdaOwner() == null) {
                collector.addExpression(element, SemanticBlockKind.CLOSURE, lambdaLabel(element), openingOf(element))
            }
        }
    }

    private fun visitFunction(function: KtNamedFunction, collector: KotlinBlockCollector) {
        if (!function.hasBody()) return
        val header = headerOf(function, bodyStart(function))
        val name = function.name
        if (name == null) {
            val body = if (function.hasBlockBody()) "{ ... }" else "= ..."
            val label = "${clipLabel(header, 60)} $body"
            collector.addExpression(function, SemanticBlockKind.CLOSURE, label, braceOf(function.bodyExpression))
            return
        }
        // `suspend fun load() = withContext(Dispatchers.IO) { ... }` is one card, so it inherits the call's facts.
        val bodyCard = expressionBodyCard(function, collector.document)
        collector.addDeclaration(
            element = function,
            kind = SemanticBlockKind.FUNCTION,
            fallbackSummary = "fun $name(...)",
            header = header,
            symbolName = name,
            extraBadges = bodyCard?.badges.orEmpty(),
            extraDetails = bodyCard?.details.orEmpty(),
            absorbed = absorbedBody(function, collector.document),
        )
    }

    private fun visitClass(klass: KtClass, collector: KotlinBlockCollector) {
        val name = klass.name
        if (klass is KtEnumEntry) {
            val body = klass.body ?: return
            collector.addDeclaration(
                element = klass,
                kind = SemanticBlockKind.TYPE,
                fallbackSummary = "${name ?: "<entry>"} { ... }",
                header = headerOf(klass, body.textRange.startOffset),
                symbolName = name,
                // The entry's own range also contains the separator, which may be a `;` on a later line.
                endOffset = body.textRange.endOffset,
            )
            return
        }
        val keyword = when {
            klass.isInterface() && klass.getFunKeyword() != null -> "fun interface"
            klass.isInterface() && klass.isSealed() -> "sealed interface"
            klass.isInterface() -> "interface"
            klass.isEnum() -> "enum class"
            klass.isAnnotation() -> "annotation class"
            klass.isData() -> "data class"
            klass.isValue() || klass.isInline() -> "value class"
            klass.isSealed() -> "sealed class"
            else -> "class"
        }
        collector.addDeclaration(
            element = klass,
            kind = SemanticBlockKind.TYPE,
            fallbackSummary = "$keyword ${name ?: "<class>"}",
            header = headerOf(klass, klass.body?.textRange?.startOffset ?: klass.textRange.endOffset),
            symbolName = name,
        )
    }

    private fun visitObject(declaration: KtObjectDeclaration, collector: KotlinBlockCollector) {
        val header = headerOf(declaration, declaration.body?.textRange?.startOffset ?: declaration.textRange.endOffset)
        if (declaration.isObjectLiteral()) {
            val label = "${clipLabel(header, 60)} { ... }"
            collector.addExpression(declaration, SemanticBlockKind.CLOSURE, label, declaration.body?.lBrace)
            return
        }
        val isCompanion = declaration.isCompanion()
        // `KtObjectDeclaration.name` invents the name "Companion" for an anonymous companion.
        val name = declaration.nameIdentifier?.text
        val keyword = when {
            isCompanion -> "companion object"
            declaration.hasModifier(KtTokens.DATA_KEYWORD) -> "data object"
            else -> "object"
        }
        collector.addDeclaration(
            element = declaration,
            kind = if (isCompanion) SemanticBlockKind.IMPL else SemanticBlockKind.TYPE,
            fallbackSummary = listOfNotNull(keyword, name).joinToString(" "),
            header = header,
            symbolName = name ?: "companion".takeIf { isCompanion },
        )
    }

    /**
     * A property computed by a multi-line delegate lambda (`by lazy { ... }`) or by its only accessor is one block.
     * With both a getter and a setter, each multi-line accessor gets its own block below the declaration.
     */
    private fun visitProperty(property: KtProperty, collector: KotlinBlockCollector) {
        val name = property.name ?: return
        val docTemplate = if (property.isLocal) CommentTemplate.LINE_COMMENT else CommentTemplate.BLOCK_DOC_LINE

        val delegateCall = property.delegateExpression?.let(::trailingCall)
        if (delegateCall != null && delegateCall.hasMultiLineTrailingLambda()) {
            collector.addDeclaration(
                element = property,
                kind = SemanticBlockKind.FUNCTION,
                fallbackSummary = "$name by ${delegateCall.calleeName()} { ... }",
                header = headerOf(property, delegateCall.lambdaArguments.first().textRange.startOffset),
                symbolName = name,
                template = docTemplate,
                absorbed = delegateCall,
            )
            return
        }

        val accessors = property.accessors.filter { it.hasBody() }
        for (accessor in accessors) {
            if (!accessor.textContains('\n')) continue
            val coversProperty = accessors.size == 1
            val propertyHead = headerOf(property, propertyHeadEnd(property))
            val accessorHead = headerOf(accessor, bodyStart(accessor))
            val bodyCard = expressionBodyCard(accessor, collector.document)
            collector.addDeclaration(
                element = if (coversProperty) property else accessor,
                kind = SemanticBlockKind.FUNCTION,
                fallbackSummary = "$name $accessorHead",
                header = "$propertyHead $accessorHead",
                symbolName = name,
                template = if (coversProperty) docTemplate else CommentTemplate.LINE_COMMENT,
                extraBadges = annotationsOf(accessor) + bodyCard?.badges.orEmpty(),
                extraDetails = bodyCard?.details.orEmpty(),
                absorbed = absorbedBody(accessor, collector.document),
            )
        }
    }

    private fun visitTry(element: KtTryExpression, collector: KotlinBlockCollector) {
        val clauses = element.catchClauses
        val label = when {
            clauses.isEmpty() -> "try / finally"
            element.finallyBlock == null -> "try / catch"
            else -> "try / catch / finally"
        }
        val caught = clauses.mapNotNull { it.catchParameter?.typeReference?.text }
        val details = if (caught.isEmpty()) emptyList() else listOf("Catches: " + compactLabel(caught.joinToString(", "), 80))
        collector.addExpression(element, SemanticBlockKind.ERROR, label, braceOf(element.tryBlock), details)
    }

    private fun braceOf(body: KtExpression?): PsiElement? = (body as? KtBlockExpression)?.lBrace

    /** The last token before a lambda's body: its arrow, or the brace if it declares no parameters. */
    private fun openingOf(lambda: KtLambdaExpression?): PsiElement? =
        lambda?.functionLiteral?.let { it.arrow ?: it.lBrace }

    /** Text left of the arrow, including any guard (`is Circle if radius > 0`). */
    private fun conditionsOf(entry: KtWhenEntry): String {
        val arrow = entry.arrow ?: return entry.text
        return entry.text.substring(0, arrow.startOffsetInParent)
    }

    private fun lambdaLabel(lambda: KtLambdaExpression): String {
        val parameters = lambda.valueParameters.joinToString(", ") { it.text }
        val body = if (parameters.isEmpty()) "{ ... }" else "{ ${clipLabel(parameters, 32)} -> ... }"
        val target = when (val parent = lambda.parent) {
            is KtValueArgument -> parent.getArgumentName()?.asName?.asString()
            is KtProperty -> parent.name
            is KtParameter -> parent.name
            is KtBinaryExpression -> parent.left?.text.takeIf { parent.operationToken == KtTokens.EQ }
            else -> null
        } ?: return body
        return "${clipLabel(target, 40)} = $body"
    }

    private fun trailingCall(expression: KtExpression): KtCallExpression? =
        (expression as? KtQualifiedExpression)?.selectorExpression as? KtCallExpression
            ?: expression as? KtCallExpression

    private fun expressionBodyCard(declaration: KtDeclarationWithBody, document: Document): KotlinCallCards.Card? {
        if (declaration.hasBlockBody()) return null
        val call = declaration.bodyExpression?.let(::trailingCall) ?: return null
        return if (call.hasMultiLineTrailingLambda()) KotlinCallCards.ofCall(call, document) else null
    }

    /**
     * The expression body of [declaration] if it starts right behind the `=`. A separate card for it would begin in
     * the middle of the signature, so the declaration's card stands for both.
     */
    private fun absorbedBody(declaration: KtDeclarationWithBody, document: Document): PsiElement? {
        val equalsOffset = declaration.equalsToken?.textRange?.startOffset ?: return null
        return declaration.bodyExpression?.takeIf {
            document.getLineNumber(it.textRange.startOffset) == document.getLineNumber(equalsOffset)
        }
    }

    private fun bodyStart(declaration: KtDeclarationWithBody): Int =
        (declaration.bodyBlockExpression ?: declaration.equalsToken)?.textRange?.startOffset
            ?: declaration.textRange.endOffset

    private fun propertyHeadEnd(property: KtProperty): Int =
        (property.equalsToken ?: property.delegate ?: property.accessors.firstOrNull())?.textRange?.startOffset
            ?: property.textRange.endOffset

    /**
     * Source text of [declaration] up to [endOffset] on one line, without its own annotations, comments, and the
     * bodies of multi-line lambda arguments. Multi-line parameter lists are joined the way one would write them on a
     * single line.
     */
    private fun headerOf(declaration: KtDeclaration, endOffset: Int): String {
        val text = StringBuilder()
        val modifiers = declaration.modifierList

        fun append(parent: PsiElement) {
            for (child in generateSequence(parent.firstChild) { it.nextSibling }) {
                when {
                    child.textRange.startOffset >= endOffset -> return
                    child is PsiWhiteSpace || child is PsiComment -> if (!text.endsWith('(')) text.append(' ')
                    parent === modifiers && isAnnotation(child) -> Unit
                    child is KtLambdaExpression && child.textContains('\n') -> text.append("{ ... }")
                    child.node.elementType == KtTokens.RPAR -> {
                        val listEnd = text.trimEnd().removeSuffix(",").length
                        text.setLength(listEnd)
                        text.append(')')
                    }
                    child.firstChild == null -> text.append(child.text)
                    else -> append(child)
                }
            }
        }
        append(declaration)
        return compactLabel(text.toString(), Int.MAX_VALUE)
    }

    private fun isAnnotation(element: PsiElement): Boolean = element is KtAnnotationEntry || element is KtAnnotation
}
