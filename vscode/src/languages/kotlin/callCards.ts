import type { SemanticBlockKind } from '../../core/blocks/models.ts';
import type { ExtractedAnnotation } from '../../core/lang/annotationBadges.ts';
import { compactLabel } from '../../core/lang/blockFactory.ts';
import type { OffsetRange } from '../../core/lang/languageSupport.ts';
import type { ParsedSource } from '../../core/source.ts';
import { ellipsized, substringAfterLast } from '../../core/text.ts';
import { firstChild, type SyntaxNode } from '../nodes.ts';
import {
    argumentsOf,
    argumentValue,
    type Call,
    callOf,
    hasMultiLineLambda,
    isPostfix,
    type KotlinTree,
    operatorOf,
    splitQualified,
    unquote,
    withoutPostfix,
} from './syntax.ts';

/** What the card of a call or another expression shows. */
export interface Card {
    readonly kind: SemanticBlockKind;
    readonly label: string;
    readonly badges?: readonly ExtractedAnnotation[];
    readonly details?: readonly string[];
}

const MAX_EXPRESSION_LENGTH = 40;
const MAX_ARGUMENTS_LENGTH = 30;
const MAX_STRING_ARGUMENT_LENGTH = 60;
const MAX_CHAIN_LENGTH = 80;
const MAX_RESOURCE_LENGTH = 60;
const MIN_PIPELINE_LINES = 3;

const SCOPE_FUNCTIONS: ReadonlySet<string> = new Set(['let', 'run', 'also', 'with']);

const RESOURCE_FUNCTIONS: ReadonlySet<string> = new Set(['use', 'useLines', 'withLock', 'withPermit', 'synchronized']);

const COROUTINE_BUILDERS: ReadonlySet<string> = new Set([
    'launch', 'async', 'coroutineScope', 'supervisorScope', 'runBlocking', 'flow', 'channelFlow', 'callbackFlow',
    'produce', 'withContext', 'withTimeout', 'withTimeoutOrNull', 'runTest',
]);

/** `apply`, `sequence { }`, and the `buildString`/`buildList`/`buildFoo` family. */
const BUILDER = /^(?:apply|sequence|iterator|build\p{Lu}\w*)$/u;

/** Collection, sequence, and flow operators that form a pipeline when chained. */
const PIPELINE_OPERATORS: ReadonlySet<string> = new Set([
    'all', 'any', 'asFlow', 'asIterable', 'asSequence', 'associate', 'associateBy', 'associateWith', 'average',
    'buffer', 'catch', 'chunked', 'collect', 'collectIndexed', 'collectLatest', 'combine', 'conflate', 'count',
    'debounce', 'distinct', 'distinctBy', 'distinctUntilChanged', 'distinctUntilChangedBy', 'drop', 'dropLast',
    'dropLastWhile', 'dropWhile', 'eachCount', 'filter', 'filterIndexed', 'filterIsInstance', 'filterKeys',
    'filterNot', 'filterNotNull', 'filterValues', 'find', 'findLast', 'first', 'firstNotNullOf',
    'firstNotNullOfOrNull', 'firstOrNull', 'flatMap', 'flatMapConcat', 'flatMapIndexed', 'flatMapLatest',
    'flatMapMerge', 'flatten', 'flowOn', 'fold', 'foldIndexed', 'foldRight', 'forEach', 'forEachIndexed',
    'groupBy', 'groupingBy', 'joinToString', 'last', 'lastOrNull', 'launchIn', 'map', 'mapIndexed',
    'mapIndexedNotNull', 'mapKeys', 'mapLatest', 'mapNotNull', 'mapTo', 'mapValues', 'max', 'maxBy', 'maxByOrNull',
    'maxOf', 'maxOfOrNull', 'maxOrNull', 'min', 'minBy', 'minByOrNull', 'minOf', 'minOfOrNull', 'minOrNull',
    'none', 'onCompletion', 'onEach', 'onEachIndexed', 'onEmpty', 'onStart', 'partition', 'reduce',
    'reduceIndexed', 'retry', 'retryWhen', 'reversed', 'runningFold', 'runningReduce', 'sample', 'scan', 'shareIn',
    'shuffled', 'single', 'singleOrNull', 'sorted', 'sortedBy', 'sortedByDescending', 'sortedDescending',
    'sortedWith', 'stateIn', 'sum', 'sumOf', 'take', 'takeLast', 'takeLastWhile', 'takeWhile', 'toList', 'toMap',
    'toMutableList', 'toMutableMap', 'toMutableSet', 'toSet', 'toSortedMap', 'toSortedSet', 'transform',
    'transformLatest', 'transformWhile', 'windowed', 'withIndex', 'zip', 'zipWithNext',
]);

/** Collapses white space in `source` and shortens it to `maxLength` characters, marking the cut with `…`. */
export function clipLabel(source: string, maxLength: number): string {
    return ellipsized(compactLabel(source, Infinity, ''), maxLength);
}

/**
 * Describes calls taking a trailing lambda (`launch { ... }`, `user?.let { ... }`, `Column { ... }`) as cards.
 *
 * Kotlin control structures, builders, and DSLs are ordinary calls, so the *name* of the callee and the position of the call
 * decide what a block means.
 */
export class CallCards {
    readonly #source: ParsedSource;
    readonly #tree: KotlinTree;
    readonly #isScript: boolean;

    constructor(source: ParsedSource, tree: KotlinTree, isScript: boolean) {
        this.#source = source;
        this.#tree = tree;
        this.#isScript = isScript;
    }

    /** Describes `call`, which ends in a multi-line lambda. */
    ofCall(call: Call): Card {
        const badges = COROUTINE_BUILDERS.has(call.name) ? this.#coroutineBadges(call) : [];
        const kind = this.#kindOf(call, badges);
        return {
            kind,
            label: this.#labelOf(call),
            badges: badges.map((badge) => ({ compact: badge, full: badge })),
            details: kind === 'RESOURCE' ? this.#managedResource(call) : [],
        };
    }

    /**
     * Describes the chain of calls ending in `chain` when it reads as one unit: a pipeline of at least two collection
     * operators over three or more lines, or several multi-line lambdas chained onto each other
     * (`runCatching { ... }.onFailure { ... }`).
     */
    ofChain(chain: SyntaxNode): Card | undefined {
        if (!isChainRoot(chain) || !this.#spansLines(chain)) {
            return undefined;
        }
        const calls = this.#chainedCalls(chain);
        const lineCount = this.#source.lineAt(chain.end) - this.#source.lineAt(chain.start) + 1;
        const operators = calls.filter((call) => call.receiver !== undefined && PIPELINE_OPERATORS.has(call.name));
        if (lineCount >= MIN_PIPELINE_LINES && operators.length >= 2) {
            return { kind: 'TRANSFORM', label: clipLabel(this.#render(chain), MAX_CHAIN_LENGTH) };
        }
        const [first, second] = calls.filter((call) => hasMultiLineLambda(this.#tree, call));
        return first && second && { ...this.ofCall(first), label: clipLabel(this.#render(chain), MAX_CHAIN_LENGTH) };
    }

    /** Describes `x?.let { ... } ?: run { ... }`, Kotlin's expression form of `if`/`else`. */
    ofElvis(expression: SyntaxNode): Card | undefined {
        const { parent } = expression;
        const isNested = parent !== undefined && isElvis(parent) && parent.children[0] === expression;
        if (!isElvis(expression) || isNested || !this.#spansLines(expression)) {
            return undefined;
        }
        const [left, right] = [expression.children[0], expression.children.at(-1)];
        return this.#endsInMultiLineLambda(left) && this.#endsInMultiLineLambda(right)
            ? { kind: 'CONTROL_FLOW', label: clipLabel(this.#render(expression), MAX_CHAIN_LENGTH) }
            : undefined;
    }

    #kindOf(call: Call, badges: readonly string[]): SemanticBlockKind {
        const { name } = call;
        if (SCOPE_FUNCTIONS.has(name)) {
            return 'CONTROL_FLOW';
        }
        if (BUILDER.test(name)) {
            return 'DSL';
        }
        if (name === 'runCatching') {
            return 'ERROR';
        }
        if (RESOURCE_FUNCTIONS.has(name)) {
            return 'RESOURCE';
        }
        if (name === 'withContext' && badges.some(isIoDispatcher)) {
            return 'IO';
        }
        if (COROUTINE_BUILDERS.has(name)) {
            return 'ASYNC';
        }
        if (name === 'repeat' || (PIPELINE_OPERATORS.has(name) && call.receiver !== undefined)) {
            return 'CLOSURE';
        }
        return /^\p{Lu}/u.test(name) || this.#isDslStatement(call) ? 'DSL' : 'CLOSURE';
    }

    /** `items.forEach { ... }`; the receiver is left out when it starts on an earlier line than the call. */
    #labelOf(call: Call): string {
        const { receiver } = call;
        if (receiver === undefined || this.#source.lineAt(call.node.start) !== this.#source.lineAt(call.callee.start)) {
            return this.#renderCall(call);
        }
        return clipLabel(this.#render(receiver.expression), MAX_EXPRESSION_LENGTH) + receiver.operator + this.#renderCall(call);
    }

    /** Source-like rendering of `expression` with lambda bodies and long argument lists elided. */
    #render(expression: SyntaxNode): string {
        // Chains are rendered from their end, elvis operators from their left side
        const after: string[] = [];
        for (let current = expression; ; ) {
            const call = callOf(this.#tree, current);
            const qualified = call === undefined ? splitQualified(current) : undefined;
            const receiver = call?.receiver ?? qualified?.receiver;
            const [first, last] = [current.children[0], current.children.at(-1)];
            if (receiver !== undefined) {
                after.push(call === undefined ? this.#clippedText(qualified?.selector) : this.#renderCall(call), receiver.operator);
                current = receiver.expression;
            } else if (first !== undefined && last !== undefined && isPostfix(current)) {
                after.push(this.#tree.textOf(last));
                current = first;
            } else if (first !== undefined && last !== undefined && isElvis(current)) {
                after.push(this.#render(last), ' ?: ');
                current = first;
            } else {
                after.push(call === undefined ? this.#clippedText(current) : this.#renderCall(call));
                return after.reverse().join('');
            }
        }
    }

    #renderCall(call: Call): string {
        const typeArguments = call.typeArguments === undefined ? '' : this.#clippedText(call.typeArguments);
        return call.name + typeArguments + this.#renderArguments(call) + (call.lambdaArgument === undefined ? '' : ' { ... }');
    }

    #renderArguments(call: Call): string {
        if (call.valueArguments === undefined) {
            return '';
        }
        const [first, second] = argumentsOf(call);
        if (first === undefined) {
            return '()';
        }
        // A lone string names the block (`get("/users")`, `test("rejects blank names")`), so it may be longer
        const isName = second === undefined && STRING_TYPES.has(argumentValue(first)?.type ?? '');
        const limit = isName ? MAX_STRING_ARGUMENT_LENGTH : MAX_ARGUMENTS_LENGTH;
        const text = this.#tree.textOf(call.valueArguments);
        return text.length - 2 <= limit && !text.includes('\n') ? text : '(...)';
    }

    #managedResource(call: Call): string[] {
        const resource = call.receiver?.expression ?? argumentsOf(call)[0];
        return resource === undefined ? [] : [`Manages: ${clipLabel(this.#tree.textOf(resource), MAX_RESOURCE_LENGTH)}`];
    }

    /**
     * Whether `call` is a statement where builders provide an implicit receiver: inside of a lambda (`get("/x") { ... }` in
     * `routing { ... }`), directly in an extension function (`fun Route.users() { ... }`), or at the top level of a script.
     * In plain Kotlin an explicit receiver (`button.onClick { ... }`) marks a callback instead.
     */
    #isDslStatement(call: Call): boolean {
        const { parent } = call.node;
        const isAnnotated = this.#tree.prefixOf(call.node).annotations.length > 0;
        if (isAnnotated || (call.receiver !== undefined && !this.#isScript)) {
            return false;
        }
        if (parent?.type === 'source_file') {
            return this.#isScript;
        }
        const owner = parent?.type === 'block' && parent.parent?.type === 'function_body' ? parent.parent.parent : undefined;
        const isExtension = FUNCTION_TYPES.has(owner?.type ?? '') && firstChild(owner, '.') !== undefined;
        return parent?.type === 'lambda_literal' || isExtension;
    }

    /** Scope and dispatchers a coroutine is started with. */
    #coroutineBadges(call: Call): string[] {
        const receiver = call.receiver && withoutPostfix(call.receiver.expression);
        const receiverName = receiver && this.#lastName(receiver);
        const scope = receiverName !== undefined && /scope$/i.test(receiverName) ? [receiverName] : [];
        // `CoroutineScope(Dispatchers.IO).launch { ... }` names the dispatcher when creating the scope
        const scopeCall = callOf(this.#tree, receiver);
        const dispatchers = [scopeCall, call]
            .flatMap((user) => (user === undefined ? [] : argumentsOf(user)))
            .flatMap((argument) => this.#dispatchersIn(argumentValue(argument)));
        return [...new Set([...scope, ...dispatchers])];
    }

    /** Dispatchers named in a coroutine context expression such as `Dispatchers.IO + handler`. */
    #dispatchersIn(context: SyntaxNode | undefined): string[] {
        const found: string[] = [];
        const pending = [context];
        while (pending.length > 0) {
            const expression = pending.pop();
            if (expression === undefined) {
                continue;
            }
            const call = callOf(this.#tree, expression);
            const qualified = splitQualified(expression);
            const receiver = call?.receiver?.expression ?? qualified?.receiver.expression;
            const name = this.#nameOf(qualified?.selector ?? expression);
            const owner = receiver && this.#lastName(receiver);
            if (qualified !== undefined && name !== undefined && owner?.toLowerCase() === 'dispatchers') {
                found.push(`${owner}.${name}`);
            } else if (name !== undefined && /dispatcher$/i.test(name)) {
                found.push(name);
            } else if (receiver !== undefined) {
                // `Dispatchers.Main.immediate` and `Dispatchers.IO.limitedParallelism(4)` derive from a dispatcher
                pending.push(receiver);
            } else if (expression.type === 'parenthesized_expression') {
                pending.push(expression.children[1]);
            } else if (expression.type === 'binary_expression' || expression.type === 'infix_expression') {
                pending.push(expression.children.at(-1), expression.children[0]);
            }
        }
        return found;
    }

    #lastName(expression: SyntaxNode): string | undefined {
        return callOf(this.#tree, expression)?.name ?? this.#nameOf(splitQualified(expression)?.selector ?? expression);
    }

    /** Text of an identifier without backticks. */
    #nameOf(node: SyntaxNode): string | undefined {
        return node.type === 'identifier' ? unquote(this.#tree.textOf(node)) : undefined;
    }

    /** All calls along `chain` in source order, looking through `!!`. */
    #chainedCalls(chain: SyntaxNode): Call[] {
        const calls: Call[] = [];
        for (let current: SyntaxNode | undefined = chain; current !== undefined; ) {
            const expression = withoutPostfix(current);
            const call = callOf(this.#tree, expression);
            if (call !== undefined) {
                calls.push(call);
            }
            current = (call ?? splitQualified(expression))?.receiver?.expression;
        }
        return calls.reverse();
    }

    #endsInMultiLineLambda(expression: SyntaxNode | undefined): boolean {
        let last = expression;
        while (last !== undefined && isElvis(last)) {
            last = last.children.at(-1);
        }
        return hasMultiLineLambda(this.#tree, callOf(this.#tree, last));
    }

    #clippedText(node: OffsetRange | undefined): string {
        return node === undefined ? '' : clipLabel(this.#tree.textOf(node), MAX_EXPRESSION_LENGTH);
    }

    #spansLines(node: SyntaxNode): boolean {
        return this.#source.lineAt(node.start) !== this.#source.lineAt(node.end);
    }
}

const STRING_TYPES: ReadonlySet<string> = new Set(['string_literal', 'multiline_string_literal']);
const FUNCTION_TYPES: ReadonlySet<string> = new Set(['function_declaration', 'anonymous_function']);

function isIoDispatcher(badge: string): boolean {
    return ['io', 'iodispatcher'].includes(substringAfterLast(badge, '.').toLowerCase());
}

function isElvis(node: SyntaxNode): boolean {
    return node.type === 'binary_expression' && operatorOf(node) === '?:';
}

/** Whether `chain` is not itself the receiver of a further call or property access. */
function isChainRoot(chain: SyntaxNode): boolean {
    let link = chain;
    while (link.parent !== undefined && isPostfix(link.parent)) {
        link = link.parent;
    }
    return !(link.parent?.type === 'navigation_expression' && link.parent.children[0] === link);
}
