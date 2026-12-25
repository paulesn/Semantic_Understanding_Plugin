package com.semanticunderstanding.lang.kotlin

import com.intellij.openapi.editor.Document
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.ExtractedAnnotation
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtScriptInitializer
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

/**
 * Describes calls taking a trailing lambda (`launch { ... }`, `user?.let { ... }`, `Column { ... }`) as cards.
 *
 * Kotlin control structures, builders, and DSLs are ordinary calls, so the callee's *name* and the call's position
 * decide what a block means. Nothing is resolved: the same rules must work on a bare syntax tree.
 */
internal object KotlinCallCards {

    /** Kind, fallback label, badges, and hover facts of a call's card. */
    class Card(
        val kind: SemanticBlockKind,
        val label: String,
        val badges: List<ExtractedAnnotation>,
        val details: List<String>,
    )

    private const val MAX_EXPRESSION_LENGTH = 40
    private const val MAX_ARGUMENTS_LENGTH = 30
    private const val MAX_STRING_ARGUMENT_LENGTH = 60
    private const val MAX_CHAIN_LENGTH = 80
    private const val MAX_RESOURCE_LENGTH = 60

    private val SCOPE_FUNCTIONS = setOf("let", "run", "also", "with")

    private val RESOURCE_FUNCTIONS = setOf("use", "useLines", "withLock", "withPermit", "synchronized")

    private val COROUTINE_BUILDERS = setOf(
        "launch", "async", "coroutineScope", "supervisorScope", "runBlocking", "flow", "channelFlow", "callbackFlow",
        "produce", "withContext", "withTimeout", "withTimeoutOrNull", "runTest",
    )

    /** `apply`, `sequence { }`, and the `buildString`/`buildList`/`buildFoo` family. */
    private val builderRegex = Regex("""apply|sequence|iterator|build\p{Lu}\w*""")

    /** Collection, sequence, and flow operators that form a pipeline when chained. */
    private val PIPELINE_OPERATORS = setOf(
        "all", "any", "asFlow", "asIterable", "asSequence", "associate", "associateBy", "associateWith", "average",
        "buffer", "catch", "chunked", "collect", "collectIndexed", "collectLatest", "combine", "conflate", "count",
        "debounce", "distinct", "distinctBy", "distinctUntilChanged", "distinctUntilChangedBy", "drop", "dropLast",
        "dropLastWhile", "dropWhile", "eachCount", "filter", "filterIndexed", "filterIsInstance", "filterKeys",
        "filterNot", "filterNotNull", "filterValues", "find", "findLast", "first", "firstNotNullOf",
        "firstNotNullOfOrNull", "firstOrNull", "flatMap", "flatMapConcat", "flatMapIndexed", "flatMapLatest",
        "flatMapMerge", "flatten", "flowOn", "fold", "foldIndexed", "foldRight", "forEach", "forEachIndexed",
        "groupBy", "groupingBy", "joinToString", "last", "lastOrNull", "launchIn", "map", "mapIndexed",
        "mapIndexedNotNull", "mapKeys", "mapLatest", "mapNotNull", "mapTo", "mapValues", "max", "maxBy", "maxByOrNull",
        "maxOf", "maxOfOrNull", "maxOrNull", "min", "minBy", "minByOrNull", "minOf", "minOfOrNull", "minOrNull",
        "none", "onCompletion", "onEach", "onEachIndexed", "onEmpty", "onStart", "partition", "reduce",
        "reduceIndexed", "retry", "retryWhen", "reversed", "runningFold", "runningReduce", "sample", "scan", "shareIn",
        "shuffled", "single", "singleOrNull", "sorted", "sortedBy", "sortedByDescending", "sortedDescending",
        "sortedWith", "stateIn", "sum", "sumOf", "take", "takeLast", "takeLastWhile", "takeWhile", "toList", "toMap",
        "toMutableList", "toMutableMap", "toMutableSet", "toSet", "toSortedMap", "toSortedSet", "transform",
        "transformLatest", "transformWhile", "windowed", "withIndex", "zip", "zipWithNext",
    )

    /** Describes [call], which ends in a multi-line lambda. */
    fun ofCall(call: KtCallExpression, document: Document): Card {
        val name = call.calleeName()
        val badges = if (name in COROUTINE_BUILDERS) coroutineBadges(call) else emptyList()
        val kind = when {
            name in SCOPE_FUNCTIONS -> SemanticBlockKind.CONTROL_FLOW
            builderRegex.matches(name) -> SemanticBlockKind.DSL
            name == "runCatching" -> SemanticBlockKind.ERROR
            name in RESOURCE_FUNCTIONS -> SemanticBlockKind.RESOURCE
            name == "withContext" && badges.any(::isIoDispatcher) -> SemanticBlockKind.IO
            name in COROUTINE_BUILDERS -> SemanticBlockKind.ASYNC
            name == "repeat" || name in PIPELINE_OPERATORS && call.qualifiedExpression() != null -> SemanticBlockKind.CLOSURE
            name.first().isUpperCase() || isDslStatement(call) -> SemanticBlockKind.DSL
            else -> SemanticBlockKind.CLOSURE
        }
        val details = if (kind == SemanticBlockKind.RESOURCE) managedResource(call) else emptyList()
        return Card(kind, labelOf(call, document), badges.map { ExtractedAnnotation(it, it) }, details)
    }

    /**
     * Describes the call chain rooted at [chain] when it reads as one unit: a pipeline of at least two collection
     * operators over three or more lines, or several multi-line lambdas chained onto each other
     * (`runCatching { ... }.onFailure { ... }`). Returns `null` otherwise.
     */
    fun ofChain(chain: KtQualifiedExpression, document: Document): Card? {
        if (!chain.textContains('\n') || !isChainRoot(chain)) return null
        val calls = chainCalls(chain)

        val range = chain.textRange
        val lineSpan = document.getLineNumber(range.endOffset) - document.getLineNumber(range.startOffset) + 1
        if (lineSpan >= 3 && calls.count { it.qualifiedExpression() != null && it.calleeName() in PIPELINE_OPERATORS } >= 2) {
            return Card(SemanticBlockKind.TRANSFORM, clipLabel(render(chain), MAX_CHAIN_LENGTH), emptyList(), emptyList())
        }

        val multiLineCalls = calls.filter { it.hasMultiLineTrailingLambda() }
        if (multiLineCalls.size < 2) return null
        val first = ofCall(multiLineCalls.first(), document)
        return Card(first.kind, clipLabel(render(chain), MAX_CHAIN_LENGTH), first.badges, first.details)
    }

    /** Describes `x?.let { ... } ?: run { ... }`, Kotlin's expression form of `if`/`else`, or returns `null`. */
    fun ofElvis(elvis: KtBinaryExpression): Card? {
        if (elvis.operationToken != KtTokens.ELVIS || !elvis.textContains('\n')) return null
        val parent = elvis.parent
        if (parent is KtBinaryExpression && parent.operationToken == KtTokens.ELVIS && parent.left === elvis) return null
        if (!endsInMultiLineLambda(elvis.left) || !endsInMultiLineLambda(elvis.right)) return null
        return Card(SemanticBlockKind.CONTROL_FLOW, clipLabel(render(elvis), MAX_CHAIN_LENGTH), emptyList(), emptyList())
    }

    /** `items.forEach { ... }`; the receiver is left out when it starts on an earlier line than the call. */
    private fun labelOf(call: KtCallExpression, document: Document): String {
        val qualified = call.qualifiedExpression() ?: return render(call)
        val startsOnCallLine =
            document.getLineNumber(qualified.textRange.startOffset) == document.getLineNumber(call.textRange.startOffset)
        if (!startsOnCallLine) return render(call)
        return clipLabel(render(qualified.receiverExpression), MAX_EXPRESSION_LENGTH) +
            qualified.operationSign.value + render(call)
    }

    /** Source-like rendering of [expression] with lambda bodies and long argument lists elided. */
    private fun render(expression: KtExpression?): String = when (expression) {
        null -> ""
        is KtQualifiedExpression ->
            render(expression.receiverExpression) + expression.operationSign.value + render(expression.selectorExpression)
        is KtCallExpression ->
            expression.calleeName() +
                clipLabel(expression.typeArgumentList?.text.orEmpty(), MAX_EXPRESSION_LENGTH) +
                renderArguments(expression) +
                if (expression.lambdaArguments.isEmpty()) "" else " { ... }"
        is KtPostfixExpression -> render(expression.baseExpression) + expression.operationReference.text
        is KtBinaryExpression ->
            if (expression.operationToken == KtTokens.ELVIS) {
                render(expression.left) + " ?: " + render(expression.right)
            } else {
                clipLabel(expression.text, MAX_EXPRESSION_LENGTH)
            }
        else -> clipLabel(expression.text, MAX_EXPRESSION_LENGTH)
    }

    private fun renderArguments(call: KtCallExpression): String {
        val list = call.valueArgumentList ?: return ""
        val arguments = list.arguments
        if (arguments.isEmpty()) return "()"
        // A lone string names the block (`get("/users")`, `test("rejects blank names")`), so it may be longer.
        val isName = arguments.size == 1 && arguments.first().getArgumentExpression() is KtStringTemplateExpression
        val limit = if (isName) MAX_STRING_ARGUMENT_LENGTH else MAX_ARGUMENTS_LENGTH
        val isShort = list.textLength - 2 <= limit && !list.textContains('\n')
        return if (isShort) list.text else "(...)"
    }

    private fun managedResource(call: KtCallExpression): List<String> {
        val resource = call.qualifiedExpression()?.receiverExpression?.text
            ?: call.valueArgumentList?.arguments?.firstOrNull()?.text
            ?: return emptyList()
        return listOf("Manages: " + clipLabel(resource, MAX_RESOURCE_LENGTH))
    }

    /**
     * Whether [call] is a statement where builders provide an implicit receiver: inside a lambda (`get("/x") { ... }`
     * in `routing { ... }`), directly in an extension function (`fun Route.users() { ... }`), or at the top level of a
     * script. In plain Kotlin an explicit receiver (`button.onClick { ... }`) marks a callback instead.
     */
    private fun isDslStatement(call: KtCallExpression): Boolean {
        val qualified = call.qualifiedExpression()
        if (qualified != null && !call.containingKtFile.isScript()) return false
        val parent = (qualified ?: call).parent
        if (parent is KtScriptInitializer) return true
        if (parent !is KtBlockExpression) return false
        val owner = parent.parent
        return owner is KtFunctionLiteral || owner is KtNamedFunction && owner.receiverTypeReference != null
    }

    private fun coroutineBadges(call: KtCallExpression): List<String> {
        val receiver = call.qualifiedExpression()?.receiverExpression?.let(::unwrap)
        val scope = receiver?.let(::lastName)?.takeIf { it.endsWith("scope", ignoreCase = true) }
        // `CoroutineScope(Dispatchers.IO).launch { ... }` names the dispatcher when creating the scope.
        val scopeCall = (receiver as? KtQualifiedExpression)?.selectorExpression ?: receiver
        val dispatchers = listOfNotNull(scopeCall as? KtCallExpression, call)
            .flatMap { it.valueArgumentList?.arguments.orEmpty() }
            .flatMap { dispatchersIn(it.getArgumentExpression()) }
        return (listOfNotNull(scope) + dispatchers).distinct()
    }

    /** Dispatchers named in a coroutine context expression such as `Dispatchers.IO + handler`. */
    private fun dispatchersIn(context: KtExpression?): List<String> = when (context) {
        is KtParenthesizedExpression -> dispatchersIn(context.expression)
        is KtBinaryExpression -> dispatchersIn(context.left) + dispatchersIn(context.right)
        is KtSimpleNameExpression ->
            listOf(context.getReferencedName()).filter { it.endsWith("dispatcher", ignoreCase = true) }
        is KtQualifiedExpression -> {
            val selector = context.selectorExpression as? KtSimpleNameExpression
            val owner = lastName(context.receiverExpression)
            if (selector != null && owner.equals("dispatchers", ignoreCase = true)) {
                listOf("$owner.${selector.getReferencedName()}")
            } else {
                // `Dispatchers.Main.immediate` and `Dispatchers.IO.limitedParallelism(4)` derive from a dispatcher.
                dispatchersIn(selector).ifEmpty { dispatchersIn(context.receiverExpression) }
            }
        }
        else -> emptyList()
    }

    private fun isIoDispatcher(badge: String): Boolean =
        badge.substringAfterLast('.').lowercase() in setOf("io", "iodispatcher")

    private fun lastName(expression: KtExpression): String? = when (expression) {
        is KtSimpleNameExpression -> expression.getReferencedName()
        is KtCallExpression -> expression.calleeName()
        is KtQualifiedExpression -> expression.selectorExpression?.let(::lastName)
        else -> null
    }

    private fun isChainRoot(chain: KtQualifiedExpression): Boolean {
        var outer = chain.parent
        while (outer is KtPostfixExpression) outer = outer.parent
        return outer !is KtQualifiedExpression
    }

    /** All calls along [chain] in source order, looking through `!!`. */
    private fun chainCalls(chain: KtExpression): List<KtCallExpression> {
        val calls = ArrayDeque<KtCallExpression>()
        var current: KtExpression? = chain
        while (current != null) {
            val expression = unwrap(current)
            current = null
            if (expression is KtCallExpression) calls.addFirst(expression)
            if (expression is KtQualifiedExpression) {
                (expression.selectorExpression as? KtCallExpression)?.let(calls::addFirst)
                current = expression.receiverExpression
            }
        }
        return calls
    }

    private fun endsInMultiLineLambda(expression: KtExpression?): Boolean = when (expression) {
        is KtCallExpression -> expression.hasMultiLineTrailingLambda()
        is KtQualifiedExpression -> endsInMultiLineLambda(expression.selectorExpression)
        is KtBinaryExpression -> expression.operationToken == KtTokens.ELVIS && endsInMultiLineLambda(expression.right)
        else -> false
    }

    private fun unwrap(expression: KtExpression): KtExpression {
        var current = expression
        while (current is KtPostfixExpression) current = current.baseExpression ?: return current
        return current
    }
}

/** Collapses whitespace in [source] and shortens it to [maxLength] characters, marking the cut with `…`. */
internal fun clipLabel(source: String, maxLength: Int): String =
    SemanticBlockFactory.ellipsized(SemanticBlockFactory.compactLabel(source, Int.MAX_VALUE, fallback = ""), maxLength)

/** The callee as written, e.g. `launch`, or `"returns null"` for string-invoked DSL blocks. */
internal fun KtCallExpression.calleeName(): String {
    val callee = calleeExpression
    return (callee as? KtSimpleNameExpression)?.getReferencedName()
        ?: SemanticBlockFactory.compactLabel(callee?.text, 40)
}

/** The `receiver.call()` expression in which this call is the selector, or `null` when it has no receiver. */
internal fun KtCallExpression.qualifiedExpression(): KtQualifiedExpression? =
    (parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression === this }

/** The trailing lambda of this call when its braces span several lines. */
internal fun KtCallExpression.hasMultiLineTrailingLambda(): Boolean =
    lambdaArguments.firstOrNull()?.getLambdaExpression()?.textContains('\n') == true

/** The call this lambda trails, looking through a label (`forEach outer@{ ... }`), or `null`. */
internal fun KtLambdaExpression.trailingLambdaOwner(): KtCallExpression? {
    val argument = parent as? KtLambdaArgument ?: parent?.parent as? KtLambdaArgument
    return argument?.parent as? KtCallExpression
}
