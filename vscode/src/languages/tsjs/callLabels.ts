import { ellipsized } from '../../core/text.ts';
import { childInField, firstChild, type SyntaxNode, type SyntaxTree } from '../nodes.ts';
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

const MAX_ARGUMENTS_LENGTH = 30;
const MAX_ABBREVIATED_LENGTH = 60;
const MAX_ROOT_LENGTH = 40;
export const MAX_LABEL_LENGTH = 80;

/** Returns the text shown between the parentheses of a call. */
export type ArgumentRenderer = (call: SyntaxNode) => string;

/**
 * Renders `expression` like its source but with bulky arguments elided, e.g. `fetch(url).then().catch()`, asking
 * `renderArguments` for the text between the parentheses of every call in the chain.
 */
export function renderCall(
    tree: SyntaxTree,
    expression: SyntaxNode | undefined,
    renderArguments: ArgumentRenderer = (call) => shortArguments(tree, call),
): string {
    let prefix = '';
    const suffixes: string[] = [];
    const finish = (root: string): string => prefix + root + suffixes.reverse().join('');

    // Receivers are nested in the calls made on them, so this goes from the end of the chain to its beginning
    let current = expression;
    while (current !== undefined) {
        if (isCall(current)) {
            suffixes.push(`(${renderArguments(current)})`);
            if (current.type === 'new_expression') {
                prefix += 'new ';
            }
            current = calleeOf(current);
        } else if (isTaggedTemplate(current)) {
            suffixes.push('(...)');
            current = calleeOf(current);
        } else if (current.type === 'non_null_expression') {
            suffixes.push('!');
            [current] = current.children;
        } else if (isReference(current) && qualifierOf(current) !== undefined) {
            const access = firstChild(current, 'optional_chain') === undefined ? '.' : '?.';
            suffixes.push(access + (referenceName(tree, current) ?? ''));
            current = qualifierOf(current);
        } else {
            return finish(codeText(tree, current, MAX_ROOT_LENGTH));
        }
    }
    return finish('...');
}

/**
 * Renders a call chain. Calls leading up to the first one in `operators` keep their arguments if these are short; from
 * there on only the names matter.
 */
export function renderChain(tree: SyntaxTree, chain: SyntaxNode, operators: ReadonlySet<string>): string {
    const firstOperator = memberCalls(chain).findLast((call) => operators.has(calleeName(tree, call) ?? ''));
    // Receivers are nested in the calls made on them, so whatever is inside of the first operator precedes it
    const label = renderCall(tree, chain, (call) =>
        firstOperator !== undefined && call !== firstOperator && call.end <= firstOperator.end ? shortArguments(tree, call) : '',
    );
    return ellipsized(label, MAX_LABEL_LENGTH);
}

/** The calls of `chain` that are made on a receiver, last one first. */
export function memberCalls(chain: SyntaxNode): SyntaxNode[] {
    const calls: SyntaxNode[] = [];
    let current: SyntaxNode | undefined = chain;
    while (current !== undefined) {
        if (isCall(current)) {
            const callee = calleeOf(current);
            if (isReference(callee) && qualifierOf(callee) !== undefined) {
                calls.push(current);
            }
            current = current.type === 'new_expression' ? undefined : callee;
        } else if (isReference(current)) {
            current = qualifierOf(current);
        } else {
            current = current.type === 'non_null_expression' ? current.children[0] : undefined;
        }
    }
    return calls;
}

/** All arguments of `call` if they are short, otherwise with literals and functions abbreviated. */
export function shortArguments(tree: SyntaxTree, call: SyntaxNode): string {
    const list = childInField(call, 'arguments');
    const values = argumentsOf(call);
    const [first] = values;
    const last = values.at(-1);
    if (list === undefined || first === undefined || last === undefined) {
        return '';
    }
    if (last.end - first.start <= MAX_ARGUMENTS_LENGTH && !tree.textOf(list).includes('\n')) {
        return codeText(tree, { start: first.start, end: last.end }, MAX_ARGUMENTS_LENGTH);
    }
    const abbreviated = values.map((value) => abbreviate(tree, unwrapped(value))).join(', ');
    return abbreviated.length <= MAX_ABBREVIATED_LENGTH ? abbreviated : '...';
}

function abbreviate(tree: SyntaxTree, argument: SyntaxNode): string {
    if (argument.type === 'object') {
        return '{…}';
    }
    if (argument.type === 'array') {
        return '[…]';
    }
    if (isFunctionExpression(argument)) {
        return '...';
    }
    if (isCall(argument)) {
        return renderCall(tree, argument, (call) => (argumentsOf(call).length === 0 ? '' : '...'));
    }
    return codeText(tree, argument, MAX_ARGUMENTS_LENGTH);
}
