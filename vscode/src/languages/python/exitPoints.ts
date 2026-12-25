import type { Node } from 'web-tree-sitter';
import { type ExitPoint, type ExitPointKind, exitLabel } from '../../core/exits/models.ts';
import type { ParsedSource } from '../../core/source.ts';
import { childOfType, fieldOf, visitNodes } from '../nodes.ts';
import { codeText } from './codeText.ts';
import { calleeOf, withItemsOf } from './describer.ts';

/** Functions raising `SystemExit` or terminating the process immediately. */
const EXITING_FUNCTIONS: ReadonlySet<string> = new Set(['sys.exit', 'exit', 'quit', 'os._exit']);

/** Constructs that are exits by themselves. */
const EXIT_KINDS_BY_TYPE: ReadonlyMap<string, ExitPointKind> = new Map([
    ['return_statement', 'RETURN'],
    ['raise_statement', 'THROW'],
    ['break_statement', 'BREAK'],
    ['continue_statement', 'CONTINUE'],
    ['yield', 'YIELD'],
    ['await', 'AWAIT'],
]);

const EXIT_TYPES: ReadonlySet<string> = new Set([
    ...EXIT_KINDS_BY_TYPE.keys(),
    'call', 'for_statement', 'for_in_clause', 'with_statement', 'finally_clause',
]);

/**
 * Finds the places where Python code leaves or suspends the surrounding function, in source order: `return`, `raise`,
 * `break`, `continue`, `yield`, `await`, `async for`, `async with`, `finally`, and calls that end the process.
 */
export function findPythonExitPoints(source: ParsedSource): ExitPoint[] {
    const exits: ExitPoint[] = [];
    visitNodes(source.root, EXIT_TYPES, (node) => {
        const exit = describe(node, source);
        if (exit !== undefined) {
            const [kind, { startIndex: offset }, label] = exit;
            exits.push({ line: source.lineAt(offset), offset, kind, label: exitLabel(label) });
        }
    });
    return exits.sort((a, b) => a.offset - b.offset);
}

/** Kind of the exit, the node marking its position, and its label, or `undefined` if `node` is no exit. */
function describe(node: Node, source: ParsedSource): readonly [ExitPointKind, Node, string] | undefined {
    const textOf = (part: Node | undefined): string => (part === undefined ? '' : codeText(source, part));
    const kind = EXIT_KINDS_BY_TYPE.get(node.type);
    if (kind !== undefined) {
        return [kind, node, textOf(node)];
    }
    switch (node.type) {
        case 'call': {
            const callee = calleeOf(node);
            const receiver = fieldOf(callee, 'object');
            // The receiver of a chain may be long
            const isName = receiver === undefined || receiver.type === 'identifier';
            return isName && EXITING_FUNCTIONS.has(textOf(callee).replaceAll(' ', '')) ? ['THROW', node, textOf(node)] : undefined;
        }
        case 'finally_clause':
            return ['FINALLY', node, 'finally'];
        default: {
            const keyword = childOfType(node, 'async');
            if (keyword === undefined) {
                return undefined;
            }
            const head =
                node.type === 'with_statement'
                    ? `with ${withItemsOf(node).map((item) => textOf(item.node)).join(', ')}`
                    : `for ${textOf(fieldOf(node, 'left'))} in ${textOf(fieldOf(node, 'right'))}`;
            return ['AWAIT', keyword, `async ${head}`];
        }
    }
}
