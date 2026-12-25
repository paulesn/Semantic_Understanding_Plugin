import type { Node, Tree } from 'web-tree-sitter';
import type { ParsedSource } from '../../core/source.ts';
import { fieldOf, parseRewritten, visitNodes } from '../nodes.ts';

/** Standard macros whose arguments are ordinary expressions, as opposed to tokens of unknown meaning. */
const EXPRESSION_MACROS: ReadonlySet<string> = new Set([
    'assert', 'assert_eq', 'assert_ne', 'debug_assert', 'debug_assert_eq', 'debug_assert_ne',
    'format', 'format_args', 'write', 'writeln', 'print', 'println', 'eprint', 'eprintln',
    'panic', 'todo', 'unimplemented', 'unreachable', 'dbg', 'vec',
]);

const MACRO_INVOCATIONS: ReadonlySet<string> = new Set(['macro_invocation']);

/** What can follow a call. After anything else, a `macro! { ... }` is a statement on its own and must stay one. */
const CONTINUES_EXPRESSION = /[ \t-\r]*(?:[;),.?}\]]|$)/y;

/** Attributes of fields, which the grammar rejects in the patterns of structs: `Config { #[cfg(unix)] ref path, .. }`. */
const FIELD_ATTRIBUTES = /#\[(?:[^[\]"]|"(?:\\[^]|[^"\\])*"|\[[^[\]]*\])*\](?=(?:[ \t-\r]*#\[[^[\]]*\])*[ \t-\r]*(?:ref[ \t-\r]+)?(?:mut[ \t-\r]+)?\w+[ \t-\r]*(?:[,}]|:(?!:)))/g;

/** Replaces the characters from `offset` on by equally many others. */
interface Replacement {
    readonly offset: number;
    readonly text: string;
}

/**
 * Calls `analyze` with a syntax tree of `source` in which the arguments of well-known macros are expressions.
 *
 * The grammar yields nothing but tokens for the arguments of a macro. Therefore the source is parsed again with calls
 * like `println!(...)` rewritten to `println_(...)`, i.e. to ordinary calls of the same length. The offsets of all nodes
 * are valid for `source`, but the text of nodes must be taken from there. The tree does not outlive the call.
 */
export function withMacroArguments<T>(source: ParsedSource, analyze: (root: Node) => T): T {
    const text = source.root.hasError ? withoutFieldAttributes(source.text) : source.text;
    const repaired = text === source.text ? undefined : parseRewritten(source, text);
    const root = repaired?.rootNode ?? source.root;
    const tree = parseMacroArguments(source, root, text);
    try {
        // Arguments that are no expressions after all must not spoil the rest of the file
        const isUsable = tree !== undefined && (!tree.rootNode.hasError || root.hasError);
        return analyze(isUsable ? tree.rootNode : root);
    } finally {
        tree?.delete();
        repaired?.delete();
    }
}

function withoutFieldAttributes(text: string): string {
    return text.replace(FIELD_ATTRIBUTES, (attribute) => attribute.replace(/[^\n]/g, ' '));
}

/** Name of the macro called by `node` without its path, or `undefined` if `node` is no macro call. */
export function macroNameOf(node: Node, source: ParsedSource): string | undefined {
    const callee = fieldOf(node, node.type === 'macro_invocation' ? 'macro' : 'function');
    const text = callee === undefined ? '' : source.text.slice(callee.startIndex, callee.endIndex);
    // The `!` of rewritten calls is part of what looks like the name of a function
    return node.type === 'macro_invocation' || text.endsWith('!') ? /\w+(?=[ \t]*!?$)/.exec(text)?.[0] : undefined;
}

/** Parses `text`, whose syntax tree has the given `root`, with rewritten macro calls. */
function parseMacroArguments(source: ParsedSource, root: Node, text: string): Tree | undefined {
    const replacements: Replacement[] = [];
    visitNodes(root, MACRO_INVOCATIONS, (invocation) => rewriteCalls(invocation, text, replacements));
    if (replacements.length === 0) {
        return undefined;
    }
    let rewritten = '';
    for (const replacement of replacements.sort((a, b) => a.offset - b.offset)) {
        rewritten += text.slice(rewritten.length, replacement.offset) + replacement.text;
    }
    return parseRewritten(source, rewritten + text.slice(rewritten.length));
}

/** Rewrites the call of a well-known macro and those in its arguments. */
function rewriteCalls(invocation: Node, text: string, replacements: Replacement[]): void {
    // Children are the name, `!`, and the arguments, just like for calls within the tokens of another macro
    const pending: Node[] = [invocation];
    for (let tokens = pending.pop(); tokens !== undefined; tokens = pending.pop()) {
        const children = tokens.children.filter((child) => !child.isExtra);
        for (const [index, child] of children.entries()) {
            const [name, bang] = [children[index - 2], children[index - 1]];
            if (child.type !== 'token_tree') {
                continue;
            }
            if (bang?.type !== '!' || (name?.type !== 'identifier' && name?.type !== 'scoped_identifier')) {
                pending.push(child);
            } else if (rewriteCall(name, bang, child, text, replacements)) {
                pending.push(child);
            }
        }
    }
}

/** Rewrites a single call and returns whether its arguments are expressions. */
function rewriteCall(name: Node, bang: Node, args: Node, text: string, replacements: Replacement[]): boolean {
    const identifier = fieldOf(name, 'name') ?? name;
    const [open, close] = [text.charAt(args.startIndex), text.charAt(args.endIndex - 1)];
    const separator = text.slice(name.endIndex, bang.endIndex);
    if (
        !EXPRESSION_MACROS.has(text.slice(identifier.startIndex, identifier.endIndex)) ||
        !/^[ \t]*!$/.test(separator) ||
        !['()', '[]', '{}'].includes(open + close)
    ) {
        return false;
    }
    if (open === '{') {
        CONTINUES_EXPRESSION.lastIndex = args.endIndex;
        if (!CONTINUES_EXPRESSION.test(text)) {
            return false;
        }
    }
    replacements.push(
        { offset: name.endIndex, text: '_'.repeat(separator.length) },
        { offset: args.startIndex, text: '(' },
        { offset: args.endIndex - 1, text: ')' },
    );
    // `vec![element; count]`
    const semicolon = open === '[' ? args.children.find((child) => child.type === ';') : undefined;
    if (semicolon !== undefined) {
        replacements.push({ offset: semicolon.startIndex, text: ',' });
    }
    return true;
}
