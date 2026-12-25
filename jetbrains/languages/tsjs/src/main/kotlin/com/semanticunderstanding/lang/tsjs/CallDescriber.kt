package com.semanticunderstanding.lang.tsjs

import com.intellij.lang.javascript.psi.JSArrayLiteralExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSExpressionStatement
import com.intellij.lang.javascript.psi.JSFunctionExpression
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSNewExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.ecma6.ES6TaggedTemplateExpression
import com.intellij.lang.javascript.psi.ecma6.TypeScriptNotNullExpression
import com.intellij.psi.PsiElement
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.ExtractedAnnotation
import com.semanticunderstanding.core.lang.SemanticBlockFactory.ellipsized

/**
 * Describes calls that are more than a call to the reader: React hooks, test cases, configuration objects, promise
 * chains, and array pipelines.
 *
 * Nothing is resolved. The *name* of a function decides what a call means, so the same rules work on a bare syntax
 * tree.
 */
internal object CallDescriber {

    /**
     * A block for a call.
     *
     * @property element Element whose lines the block covers.
     * @property minLines Lines the call must span to be worth folding.
     * @property callback Function argument represented by this block, which therefore gets no block of its own.
     */
    class CallBlock(
        val element: PsiElement,
        val spec: BlockSpec,
        val minLines: Int = 2,
        val callback: JSFunctionExpression? = null,
    )

    /** Lines a literal must span to be worth folding. */
    const val MIN_LITERAL_LINES = 5

    private const val MIN_PIPELINE_LINES = 3
    private const val MIN_PIPELINE_CALLS = 2
    private const val MAX_TEST_NAME_LENGTH = 60
    private const val MAX_DEPENDENCY_LENGTH = 40
    private const val MAX_BADGE_LENGTH = 30

    private val hookRegex = Regex("""use[A-Z]\w*""")

    /** Hooks running a side effect after rendering. */
    private val EFFECT_HOOKS = setOf("useEffect", "useLayoutEffect", "useInsertionEffect")

    /** Hooks whose argument after the function is always a dependency list, even if it is not written as an array. */
    private val DEPENDENCY_HOOKS = EFFECT_HOOKS + setOf("useMemo", "useCallback", "useImperativeHandle")

    /** Hooks taking an initial value after the function, which may be an array as well. */
    private val STATE_HOOKS = setOf("useReducer", "useActionState", "useFormState", "useOptimistic")

    private val TEST_FUNCTIONS = setOf(
        "describe", "context", "suite", "it", "test", "specify",
        "before", "after", "beforeEach", "afterEach", "beforeAll", "afterAll", "setup", "teardown",
    )

    /** What may follow the name of a test function, so `context.on(...)` is not taken for a test. */
    private val TEST_MODIFIERS = TEST_FUNCTIONS + setOf(
        "only", "skip", "todo", "each", "for", "concurrent", "sequential", "serial", "parallel", "failing", "fails",
        "fixme", "step", "runIf", "skipIf",
    )

    private val defineRegex = Regex("""define[A-Z]\w*""")

    /** Functions whose main argument is a configuration object, schema, or table, by last name segment. */
    private val CONFIG_FUNCTIONS = setOf(
        // State management and data fetching
        "createSlice", "createAsyncThunk", "createSelector", "createApi", "configureStore", "createStore",
        "createMachine", "createTRPCRouter", "router",
        // Schemas (Zod, Yup, Joi, Valibot, Mongoose, Drizzle)
        "object", "strictObject", "looseObject", "Schema", "pgTable", "mysqlTable", "sqliteTable",
        // Routing, theming, and tooling
        "createRouter", "createBrowserRouter", "createHashRouter", "createTheme", "extendTheme", "makeStyles",
        "cva", "tv", "createConfig", "createEnv", "freeze",
    )

    /** Configuration functions whose last name segment alone is too common. */
    private val QUALIFIED_CONFIG_FUNCTIONS = setOf("StyleSheet.create", "axios.create", "tseslint.config")

    private val PROMISE_COMBINATORS = setOf("Promise.all", "Promise.allSettled", "Promise.race", "Promise.any")
    private val PROMISE_OPERATORS = setOf("then", "catch", "finally")

    /** Methods telling a pipeline from other fluent APIs such as query builders. */
    private val ARRAY_OPERATORS = setOf(
        "map", "filter", "reduce", "reduceRight", "flatMap", "flat", "sort", "toSorted", "forEach",
    )

    private val JSX_LOOP_OPERATORS = setOf("map", "flatMap")

    /** Describes the multi-line [call], or returns `null` when it is an ordinary one. */
    fun describe(call: JSCallExpression): CallBlock? =
        testCase(call) ?: hook(call) ?: configuration(call) ?: promiseCombinator(call) ?: chain(call)

    /** `it("adds numbers", () => { ... })`, `beforeEach(...)`, `test.each(table)("adds %i", ...)`. */
    private fun testCase(call: JSCallExpression): CallBlock? {
        if (!isTestFunction(call.methodExpression)) return null
        val binding = ValueBinding.of(call)?.takeIf { it.owner is JSExpressionStatement && it.symbolName == null }
        val callback = call.arguments.lastOrNull { it is JSFunctionExpression } as? JSFunctionExpression
        if (binding == null || callback == null) return null
        val name = (call.arguments.first() as? JSLiteralExpression)?.codeText(MAX_TEST_NAME_LENGTH)
        return CallBlock(
            element = binding.owner,
            spec = BlockSpec(
                kind = SemanticBlockKind.DSL,
                label = CallLabels.render(call) { if (it === call) name ?: "..." else "..." },
                bodyStart = bodyStartOf(callback),
            ),
            callback = callback,
        )
    }

    /** `useEffect(() => { ... }, [a, b])`, `const x = useMemo(...)`, and custom hooks taking a function. */
    private fun hook(call: JSCallExpression): CallBlock? {
        val name = call.calleeName() ?: return null
        if (!hookRegex.matches(name)) return null
        val callback = firstFunction(call) ?: return null
        val nextArgument = call.arguments.getOrNull(call.arguments.indexOf(callback) + 1)
        val dependencies = nextArgument?.takeIf { name !in STATE_HOOKS }

        val binding = ValueBinding.of(call)
        val source = CallLabels.render(call) { if (it === call) "..." else CallLabels.shortArguments(it) }
        return CallBlock(
            element = binding?.owner ?: call,
            spec = BlockSpec(
                kind = SemanticBlockKind.DSL,
                label = label(binding, source),
                annotations = listOfNotNull((dependencies as? JSArrayLiteralExpression)?.let(::dependencyBadge)),
                details = listOfNotNull(dependencyFact(name, dependencies)),
                bodyStart = bodyStartOf(callback),
            ),
            callback = callback,
        )
    }

    private fun dependencyBadge(dependencies: JSArrayLiteralExpression): ExtractedAnnotation {
        val names = namesOf(dependencies)
        return ExtractedAnnotation(compact = "deps[${ellipsized(names, MAX_BADGE_LENGTH)}]", full = "deps: [$names]")
    }

    /** When the hook called [name] runs again, given the argument after its function. */
    private fun dependencyFact(name: String, dependencies: JSExpression?): String? = when {
        dependencies is JSArrayLiteralExpression && dependencies.expressions.isNotEmpty() ->
            "Depends on: ${namesOf(dependencies)}"
        dependencies is JSArrayLiteralExpression -> "Runs once after mounting".takeIf { name in EFFECT_HOOKS }
        dependencies == null -> "Runs after every render".takeIf { name in EFFECT_HOOKS }
        else -> "Depends on: ${dependencies.codeText(MAX_DEPENDENCY_LENGTH)}".takeIf { name in DEPENDENCY_HOOKS }
    }

    private fun namesOf(dependencies: JSArrayLiteralExpression): String =
        dependencies.expressions.joinToString { it.codeText(MAX_DEPENDENCY_LENGTH) }

    /** `const store = configureStore({ ... })`, `z.object({ ... }).strict()`, `export default defineConfig({ ... })` */
    private fun configuration(call: JSCallExpression): CallBlock? {
        if (!isConfigurationCall(call)) return null
        val payload = call.arguments.map { it.unwrapped() }.firstOrNull {
            (it is JSObjectLiteralExpression || it is JSArrayLiteralExpression || it is JSFunctionExpression) &&
                it.text.count { char -> char == '\n' } >= MIN_LITERAL_LINES - 1
        } ?: return null

        val chain = outermostLink(call)
        val binding = ValueBinding.of(chain)
        return CallBlock(
            element = binding?.owner ?: chain,
            spec = BlockSpec(
                kind = SemanticBlockKind.DSL,
                label = label(binding, CallLabels.render(chain)),
                bodyStart = if (payload is JSFunctionExpression) bodyStartOf(payload) else payload.startOffset,
            ),
            callback = payload as? JSFunctionExpression,
        )
    }

    private fun isConfigurationCall(call: JSCallExpression): Boolean {
        val callee = call.methodExpression as? JSReferenceExpression ?: return false
        val name = callee.referenceName ?: return false
        if (name in CONFIG_FUNCTIONS || defineRegex.matches(name) || hookRegex.matches(name)) return true
        return qualifiedName(callee) in QUALIFIED_CONFIG_FUNCTIONS
    }

    /** `Promise.all([ ... ])`. */
    private fun promiseCombinator(call: JSCallExpression): CallBlock? {
        if (call is JSNewExpression || isInnerLink(call)) return null
        val callee = call.methodExpression as? JSReferenceExpression ?: return null
        if (qualifiedName(callee) !in PROMISE_COMBINATORS) return null
        return CallBlock(call, BlockSpec(SemanticBlockKind.ASYNC, label(binding = null, CallLabels.render(call))))
    }

    /** `fetch(url).then(...).catch(...)` or `items.filter(...).map(...)`; receivers are part of the outermost call. */
    private fun chain(call: JSCallExpression): CallBlock? {
        if (call is JSNewExpression || isInnerLink(call)) return null
        val calls = CallLabels.memberCalls(call)
        if (calls.any { it.calleeName() in PROMISE_OPERATORS }) {
            return CallBlock(call, BlockSpec(SemanticBlockKind.ASYNC, CallLabels.renderChain(call, PROMISE_OPERATORS)))
        }
        if (calls.size < MIN_PIPELINE_CALLS || calls.none { it.calleeName() in ARRAY_OPERATORS }) return null
        return CallBlock(
            element = call,
            spec = BlockSpec(SemanticBlockKind.TRANSFORM, CallLabels.renderChain(call, ARRAY_OPERATORS)),
            minLines = MIN_PIPELINE_LINES,
        )
    }

    /**
     * Describes `items.map(item => <li>...</li>)` between JSX tags, where it plays the role of a loop, by its label
     * and callback. Returns `null` for other calls.
     */
    fun jsxLoop(expression: JSExpression): Pair<String, JSFunctionExpression>? {
        val call = expression.unwrapped() as? JSCallExpression ?: return null
        val callback = firstFunction(call) ?: return null
        val calls = CallLabels.memberCalls(call)
        if (calls.firstOrNull() !== call || call.calleeName() !in JSX_LOOP_OPERATORS) return null
        val operators = calls.filter { it.calleeName() in ARRAY_OPERATORS }
        val label = CallLabels.render(call) {
            when {
                it === call -> "…"
                it in operators -> ""
                else -> CallLabels.shortArguments(it)
            }
        }
        return ellipsized(label, CallLabels.MAX_LABEL_LENGTH) to callback
    }

    private fun label(binding: ValueBinding?, call: String): String =
        ellipsized(binding?.prefix.orEmpty() + call, CallLabels.MAX_LABEL_LENGTH)

    /** Whether [callee] is `it`, `it.only`, `it.each(table)`, or the like. */
    private fun isTestFunction(callee: JSExpression?): Boolean = when (callee) {
        is JSNewExpression -> false
        is JSCallExpression -> isTestFunction(callee.methodExpression)
        is ES6TaggedTemplateExpression -> isTestFunction(callee.tag)
        is JSReferenceExpression -> when (val qualifier = callee.qualifier) {
            null -> callee.referenceName in TEST_FUNCTIONS
            else -> callee.referenceName in TEST_MODIFIERS && isTestFunction(qualifier)
        }
        else -> false
    }

    /** `Promise.all` for a reference consisting of exactly two names. */
    private fun qualifiedName(reference: JSReferenceExpression): String? {
        val qualifier = reference.qualifier as? JSReferenceExpression ?: return null
        return if (qualifier.qualifier == null) "${qualifier.referenceName}.${reference.referenceName}" else null
    }

    /** The last call made on the result of [call], as in `z.object({ ... }).partial().strict()`, or [call] itself. */
    private fun outermostLink(call: JSCallExpression): JSCallExpression {
        var outermost = call
        while (true) outermost = nextLink(outermost) ?: return outermost
    }

    private fun isInnerLink(call: JSCallExpression): Boolean = nextLink(call) != null

    /** The call whose callee is a member of what [call] returns. */
    private fun nextLink(call: JSCallExpression): JSCallExpression? {
        var member: PsiElement = call.parent
        while (member is TypeScriptNotNullExpression) member = member.parent
        if (member !is JSReferenceExpression) return null
        var user: PsiElement = member
        while (user is JSReferenceExpression || user is TypeScriptNotNullExpression) user = user.parent
        return user as? JSCallExpression
    }

    private fun firstFunction(call: JSCallExpression): JSFunctionExpression? =
        call.arguments.firstNotNullOfOrNull { it as? JSFunctionExpression }

    private fun bodyStartOf(function: JSFunctionExpression): Int? = FunctionShape.of(function)?.bodyBracketOffset
}
