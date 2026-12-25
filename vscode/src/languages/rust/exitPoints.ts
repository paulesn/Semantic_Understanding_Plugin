import type { Node } from 'web-tree-sitter';
import { type ExitPoint, type ExitPointKind, exitLabel } from '../../core/exits/models.ts';
import type { ParsedSource } from '../../core/source.ts';
import { childOfType, visitNodes } from '../nodes.ts';
import { macroNameOf, withMacroArguments } from './macros.ts';

/** Macros that panic (`panic!`, ...) or return an error (`bail!`, `ensure!`; anyhow, eyre, snafu). */
const EXITING_MACROS: ReadonlySet<string> = new Set(['panic', 'todo', 'unimplemented', 'unreachable', 'bail', 'ensure']);

const EXIT_TYPES: ReadonlySet<string> = new Set([
    'try_expression', 'await_expression', 'return_expression', 'break_expression', 'continue_expression',
    'macro_invocation', 'call_expression',
]);

/**
 * Finds the places where Rust code leaves or suspends the surrounding function, in source order: `?`, `return`, `break`,
 * `continue`, `.await`, and macros that diverge or return early.
 *
 * Arguments of the standard formatting and assertion macros, `vec!`, and `dbg!` are searched as well because they are known
 * to be expressions. Other macros receive tokens whose meaning is unknown.
 */
export function findRustExitPoints(source: ParsedSource): ExitPoint[] {
    return withMacroArguments(source, (root) => {
        const exits: ExitPoint[] = [];
        visitNodes(root, EXIT_TYPES, (node) => {
            const exit = describe(node, source);
            if (exit !== undefined) {
                const [kind, { startIndex: offset }] = exit;
                const label = exitLabel(source.text.slice(node.startIndex, wholeExit(node).endIndex));
                exits.push({ line: source.lineAt(offset), offset, kind, label });
            }
        });
        return exits.sort((a, b) => a.offset - b.offset);
    });
}

/**
 * The expression including the value that `node` leaves with. The grammar takes `break (a, b)` for a call, `break [a]` for an
 * index, and `break -a` for a subtraction, each of a `break` without a value.
 */
function wholeExit(node: Node): Node {
    let whole = node;
    if (node.type === 'break_expression') {
        while (whole.parent?.type.endsWith('_expression') && whole.parent.startIndex === node.startIndex) {
            whole = whole.parent;
        }
    }
    return whole;
}

/** Kind of the exit and the node marking its position, or `undefined` if `node` is no exit. */
function describe(node: Node, source: ParsedSource): readonly [ExitPointKind, Node] | undefined {
    switch (node.type) {
        case 'try_expression':
            // In a chain, the operator may be far below the start of the expression
            return ['PROPAGATE', childOfType(node, '?') ?? node];
        case 'await_expression':
            return ['AWAIT', childOfType(node, 'await') ?? node];
        case 'return_expression':
            return ['RETURN', node];
        case 'break_expression':
            return ['BREAK', node];
        case 'continue_expression':
            return ['CONTINUE', node];
        default:
            return EXITING_MACROS.has(macroNameOf(node, source) ?? '') ? ['THROW', node] : undefined;
    }
}
