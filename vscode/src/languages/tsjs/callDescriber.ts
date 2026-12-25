import type { ExtractedAnnotation } from '../../core/lang/annotationBadges.ts';
import { ellipsized } from '../../core/text.ts';
import type { SyntaxNode, SyntaxTree } from '../nodes.ts';
import type { TsJsBlock } from './blockCollector.ts';
import { MAX_LABEL_LENGTH, memberCalls, renderCall, renderChain, shortArguments } from './callLabels.ts';
import { bodyBracketOffset } from './functionShape.ts';
import {
    argumentsOf,
    calleeName,
    calleeOf,
    codeText,
    isCall,
    isFunctionExpression,
    isReference,
    isTaggedTemplate,
    qualifierOf,
    referenceName,
    unwrapped,
} from './syntax.ts';
import { bindingOf, type ValueBinding } from './valueBinding.ts';

/** A block for a call that is more than a call to the reader. */
export interface CallBlock {
    /** Node whose lines the block covers. */
    readonly owner: SyntaxNode;
    readonly block: TsJsBlock;
    /** Lines the call must span to be worth folding. */
    readonly minLines: number;
    /** Function argument represented by this block, which therefore gets no block of its own. */
    readonly callback?: SyntaxNode | undefined;
}

/** Lines a literal must span to be worth folding. */
export const MIN_LITERAL_LINES = 5;

const MIN_CALL_LINES = 2;
const MIN_PIPELINE_LINES = 3;
const MIN_PIPELINE_CALLS = 2;
const MAX_TEST_NAME_LENGTH = 60;
const MAX_DEPENDENCY_LENGTH = 40;
const MAX_BADGE_LENGTH = 30;

const HOOK_NAME = /^use[A-Z]\w*$/;

/** Hooks running a side effect after rendering. */
const EFFECT_HOOKS: ReadonlySet<string> = new Set(['useEffect', 'useLayoutEffect', 'useInsertionEffect']);

/** Hooks whose argument after the function is always a dependency list, even if it is not written as an array. */
const DEPENDENCY_HOOKS: ReadonlySet<string> = new Set([...EFFECT_HOOKS, 'useMemo', 'useCallback', 'useImperativeHandle']);

/** Hooks taking an initial value after the function, which may be an array as well. */
const STATE_HOOKS: ReadonlySet<string> = new Set(['useReducer', 'useActionState', 'useFormState', 'useOptimistic']);

const TEST_FUNCTIONS: ReadonlySet<string> = new Set([
    ...['describe', 'context', 'suite', 'it', 'test', 'specify'],
    ...['before', 'after', 'beforeEach', 'afterEach', 'beforeAll', 'afterAll', 'setup', 'teardown'],
]);

/** What may follow the name of a test function, so `context.on(...)` is not taken for a test. */
const TEST_MODIFIERS: ReadonlySet<string> = new Set([
    ...TEST_FUNCTIONS,
    ...['only', 'skip', 'todo', 'each', 'for', 'concurrent', 'sequential', 'serial', 'parallel', 'failing', 'fails'],
    ...['fixme', 'step', 'runIf', 'skipIf'],
]);

const TEST_NAMES: ReadonlySet<string> = new Set(['string', 'template_string', 'number', 'regex', 'true', 'false', 'null']);

const DEFINE_NAME = /^define[A-Z]\w*$/;

/** Functions whose main argument is a configuration object, schema, or table, by last name segment. */
const CONFIG_FUNCTIONS: ReadonlySet<string> = new Set([
    // State management and data fetching
    ...['createSlice', 'createAsyncThunk', 'createSelector', 'createApi', 'configureStore', 'createStore'],
    ...['createMachine', 'createTRPCRouter', 'router'],
    // Schemas (Zod, Yup, Joi, Valibot, Mongoose, Drizzle)
    ...['object', 'strictObject', 'looseObject', 'Schema', 'pgTable', 'mysqlTable', 'sqliteTable'],
    // Routing, theming, and tooling
    ...['createRouter', 'createBrowserRouter', 'createHashRouter', 'createTheme', 'extendTheme', 'makeStyles'],
    ...['cva', 'tv', 'createConfig', 'createEnv', 'freeze'],
]);

/** Configuration functions whose last name segment alone is too common. */
const QUALIFIED_CONFIG_FUNCTIONS: ReadonlySet<string> = new Set(['StyleSheet.create', 'axios.create', 'tseslint.config']);

const PROMISE_COMBINATORS: ReadonlySet<string> = new Set(['Promise.all', 'Promise.allSettled', 'Promise.race', 'Promise.any']);
const PROMISE_OPERATORS: ReadonlySet<string> = new Set(['then', 'catch', 'finally']);

/** Methods telling a pipeline from other fluent APIs such as query builders. */
const ARRAY_OPERATORS: ReadonlySet<string> = new Set([
    ...['map', 'filter', 'reduce', 'reduceRight', 'flatMap', 'flat', 'sort', 'toSorted', 'forEach'],
]);

const JSX_LOOP_OPERATORS: ReadonlySet<string> = new Set(['map', 'flatMap']);

/**
 * Describes the multi-line `call` if it is a React hook, test case, configuration object, promise chain, or array
 * pipeline; returns `undefined` when it is an ordinary one.
 *
 * Nothing is resolved: the name of a function decides what a call means.
 */
export function describeCall(tree: SyntaxTree, call: SyntaxNode): CallBlock | undefined {
    return (
        describeTest(tree, call) ??
        describeHook(tree, call) ??
        describeConfiguration(tree, call) ??
        describePromiseOrPipeline(tree, call)
    );
}

/** `it("adds numbers", () => { ... })`, `beforeEach(...)`, `test.each(table)("adds %i", ...)`. */
function describeTest(tree: SyntaxTree, call: SyntaxNode): CallBlock | undefined {
    if (call.type === 'new_expression' || !isTestFunction(tree, calleeOf(call))) {
        return undefined;
    }
    const binding = bindingOf(tree, call);
    const values = argumentsOf(call);
    const callback = values.findLast(isFunctionExpression);
    if (binding?.owner.type !== 'expression_statement' || binding.symbolName !== undefined || callback === undefined) {
        return undefined;
    }
    const [first] = values;
    const name = first !== undefined && TEST_NAMES.has(first.type) ? codeText(tree, first, MAX_TEST_NAME_LENGTH) : '...';
    return {
        owner: binding.owner,
        block: {
            kind: 'DSL',
            label: renderCall(tree, call, (it) => (it === call ? name : '...')),
            bodyStart: bodyBracketOffset(tree, callback),
        },
        minLines: MIN_CALL_LINES,
        callback,
    };
}

/** `useEffect(() => { ... }, [a, b])`, `const x = useMemo(...)`, and custom hooks taking a function. */
function describeHook(tree: SyntaxTree, call: SyntaxNode): CallBlock | undefined {
    const name = calleeName(tree, call);
    const values = argumentsOf(call);
    const callback = values.find(isFunctionExpression);
    if (name === undefined || callback === undefined || !HOOK_NAME.test(name)) {
        return undefined;
    }
    const dependencies = STATE_HOOKS.has(name) ? undefined : values[values.indexOf(callback) + 1];
    const fact = dependencyFact(tree, name, dependencies);
    const binding = bindingOf(tree, call);
    const source = renderCall(tree, call, (it) => (it === call ? '...' : shortArguments(tree, it)));
    return {
        owner: binding?.owner ?? call,
        block: {
            kind: 'DSL',
            label: labelOf(binding, source),
            annotations: dependencies?.type === 'array' ? [dependencyBadge(tree, dependencies)] : [],
            details: fact === undefined ? [] : [fact],
            bodyStart: bodyBracketOffset(tree, callback),
        },
        minLines: MIN_CALL_LINES,
        callback,
    };
}

function dependencyBadge(tree: SyntaxTree, dependencies: SyntaxNode): ExtractedAnnotation {
    const names = namesIn(tree, dependencies);
    return { compact: `deps[${ellipsized(names, MAX_BADGE_LENGTH)}]`, full: `deps: [${names}]` };
}

/** When the hook called `name` runs again, given the argument after its function. */
function dependencyFact(tree: SyntaxTree, name: string, dependencies: SyntaxNode | undefined): string | undefined {
    if (dependencies === undefined) {
        return EFFECT_HOOKS.has(name) ? 'Runs after every render' : undefined;
    }
    if (dependencies.type === 'array') {
        const names = namesIn(tree, dependencies);
        if (names !== '') {
            return `Depends on: ${names}`;
        }
        return EFFECT_HOOKS.has(name) ? 'Runs once after mounting' : undefined;
    }
    return DEPENDENCY_HOOKS.has(name) ? `Depends on: ${codeText(tree, dependencies, MAX_DEPENDENCY_LENGTH)}` : undefined;
}

function namesIn(tree: SyntaxTree, dependencies: SyntaxNode): string {
    return dependencies.children
        .filter((child) => child.isNamed)
        .map((child) => codeText(tree, child, MAX_DEPENDENCY_LENGTH))
        .join(', ');
}

/** `const store = configureStore({ ... })`, `z.object({ ... }).strict()`, `export default defineConfig({ ... })` */
function describeConfiguration(tree: SyntaxTree, call: SyntaxNode): CallBlock | undefined {
    if (!isConfigurationCall(tree, call)) {
        return undefined;
    }
    const payload = argumentsOf(call)
        .map(unwrapped)
        .find((value) => (value.type === 'object' || value.type === 'array' || isFunctionExpression(value)) && isLong(tree, value));
    if (payload === undefined) {
        return undefined;
    }
    const chain = outermostLink(call);
    const binding = bindingOf(tree, chain);
    const callback = isFunctionExpression(payload) ? payload : undefined;
    return {
        owner: binding?.owner ?? chain,
        block: {
            kind: 'DSL',
            label: labelOf(binding, renderCall(tree, chain)),
            bodyStart: callback === undefined ? payload.start : bodyBracketOffset(tree, callback),
        },
        minLines: MIN_CALL_LINES,
        callback,
    };
}

function isLong(tree: SyntaxTree, node: SyntaxNode): boolean {
    let lineBreaks = 0;
    for (let index = tree.text.indexOf('\n', node.start); index >= 0 && index < node.end; index = tree.text.indexOf('\n', index + 1)) {
        if (++lineBreaks >= MIN_LITERAL_LINES - 1) {
            return true;
        }
    }
    return false;
}

function isConfigurationCall(tree: SyntaxTree, call: SyntaxNode): boolean {
    const callee = calleeOf(call);
    const name = referenceName(tree, callee);
    if (callee === undefined || name === undefined) {
        return false;
    }
    return (
        CONFIG_FUNCTIONS.has(name) ||
        DEFINE_NAME.test(name) ||
        HOOK_NAME.test(name) ||
        QUALIFIED_CONFIG_FUNCTIONS.has(qualifiedName(tree, callee) ?? '')
    );
}

/**
 * `Promise.all([ ... ])`, `fetch(url).then(...).catch(...)`, or `items.filter(...).map(...)`; receivers are part of the
 * outermost call.
 */
function describePromiseOrPipeline(tree: SyntaxTree, call: SyntaxNode): CallBlock | undefined {
    if (call.type === 'new_expression' || nextLink(call) !== undefined) {
        return undefined;
    }
    if (PROMISE_COMBINATORS.has(qualifiedName(tree, calleeOf(call)) ?? '')) {
        const label = ellipsized(renderCall(tree, call), MAX_LABEL_LENGTH);
        return { owner: call, block: { kind: 'ASYNC', label }, minLines: MIN_CALL_LINES };
    }
    const calls = memberCalls(call);
    const isAnyCalled = (names: ReadonlySet<string>): boolean => calls.some((it) => names.has(calleeName(tree, it) ?? ''));
    if (isAnyCalled(PROMISE_OPERATORS)) {
        const label = renderChain(tree, call, PROMISE_OPERATORS);
        return { owner: call, block: { kind: 'ASYNC', label }, minLines: MIN_CALL_LINES };
    }
    if (calls.length < MIN_PIPELINE_CALLS || !isAnyCalled(ARRAY_OPERATORS)) {
        return undefined;
    }
    const label = renderChain(tree, call, ARRAY_OPERATORS);
    return { owner: call, block: { kind: 'TRANSFORM', label }, minLines: MIN_PIPELINE_LINES };
}

/**
 * Describes `items.map(item => <li>...</li>)` between JSX tags, where it plays the role of a loop, by its label and
 * callback. Returns `undefined` for other expressions.
 */
export function describeJsxLoop(
    tree: SyntaxTree,
    expression: SyntaxNode,
): { readonly label: string; readonly callback: SyntaxNode } | undefined {
    const call = unwrapped(expression);
    const callback = isCall(call) ? argumentsOf(call).find(isFunctionExpression) : undefined;
    if (callback === undefined || !JSX_LOOP_OPERATORS.has(calleeName(tree, call) ?? '')) {
        return undefined;
    }
    const calls = memberCalls(call);
    if (calls[0] !== call) {
        return undefined;
    }
    const operators = new Set(calls.filter((it) => ARRAY_OPERATORS.has(calleeName(tree, it) ?? '')));
    const label = renderCall(tree, call, (it) => {
        if (it === call) {
            return '…';
        }
        return operators.has(it) ? '' : shortArguments(tree, it);
    });
    return { label: ellipsized(label, MAX_LABEL_LENGTH), callback };
}

function labelOf(binding: ValueBinding | undefined, call: string): string {
    return ellipsized((binding?.prefix ?? '') + call, MAX_LABEL_LENGTH);
}

/** Whether `callee` is `it`, `it.only`, `it.each(table)`, or the like. */
function isTestFunction(tree: SyntaxTree, callee: SyntaxNode | undefined): boolean {
    let current = callee;
    while (current !== undefined) {
        if (isReference(current)) {
            const name = referenceName(tree, current) ?? '';
            const qualifier = qualifierOf(current);
            if (qualifier === undefined) {
                return TEST_FUNCTIONS.has(name);
            }
            if (!TEST_MODIFIERS.has(name)) {
                return false;
            }
            current = qualifier;
        } else if (isTaggedTemplate(current) || (isCall(current) && current.type !== 'new_expression')) {
            current = calleeOf(current);
        } else {
            return false;
        }
    }
    return false;
}

/** `Promise.all` for a reference consisting of exactly two names. */
export function qualifiedName(tree: SyntaxTree, reference: SyntaxNode | undefined): string | undefined {
    const qualifier = reference?.type === 'member_expression' ? qualifierOf(reference) : undefined;
    if (!isReference(qualifier) || qualifierOf(qualifier) !== undefined) {
        return undefined;
    }
    return `${referenceName(tree, qualifier)}.${referenceName(tree, reference)}`;
}

/** The last call made on the result of `call`, as in `z.object({ ... }).partial().strict()`, or `call` itself. */
function outermostLink(call: SyntaxNode): SyntaxNode {
    let outermost = call;
    for (let next = nextLink(call); next !== undefined; next = nextLink(next)) {
        outermost = next;
    }
    return outermost;
}

/** The call whose callee is a member of what `call` returns. */
function nextLink(call: SyntaxNode): SyntaxNode | undefined {
    let member = call.parent;
    while (member?.type === 'non_null_expression') {
        member = member.parent;
    }
    if (member?.type !== 'member_expression') {
        return undefined;
    }
    let user: SyntaxNode | undefined = member;
    while (user?.type === 'member_expression' || user?.type === 'non_null_expression') {
        user = user.parent;
    }
    return isCall(user) ? user : undefined;
}
