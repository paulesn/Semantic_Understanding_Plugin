import type { Node } from 'web-tree-sitter';
import type { ParsedSource } from '../../core/source.ts';
import { collapseWhitespace, trim } from '../../core/text.ts';

/** Nodes that can appear anywhere between the tokens of the actual code. */
const TRIVIA: ReadonlySet<string> = new Set(['comment', 'line_continuation']);

/** Joined source text of consecutive `nodes` on a single line, without comments and line continuations. */
export function codeText(source: ParsedSource, ...nodes: readonly Node[]): string {
    let text = '';
    let end = nodes[0]?.startIndex ?? 0;
    for (const node of nodes) {
        text += node.startIndex > end ? ' ' : '';
        text += withoutTrivia(source, node);
        end = node.endIndex;
    }
    return trim(collapseWhitespace(text));
}

function withoutTrivia(source: ParsedSource, node: Node): string {
    const raw = source.text.slice(node.startIndex, node.endIndex);
    if (!/[#\\]/.test(raw)) {
        return raw;
    }
    let text = '';
    let end = node.startIndex;
    const cursor = node.walk();
    try {
        while (true) {
            // Whatever is in a string belongs to its text
            const isToken = (cursor.nodeType === 'string' && cursor.nodeIsNamed) || !cursor.gotoFirstChild();
            if (!isToken) {
                continue;
            }
            if (!TRIVIA.has(cursor.nodeType)) {
                // Not every line continuation has a node of its own, but none is part of a token
                text += cursor.startIndex > end ? ' ' : '';
                text += source.text.slice(cursor.startIndex, cursor.endIndex);
                end = cursor.endIndex;
            }
            while (!cursor.gotoNextSibling()) {
                if (!cursor.gotoParent()) {
                    return text;
                }
            }
        }
    } finally {
        cursor.delete();
    }
}

/** End offset of the last actual code of `node`; the grammar attaches trailing comments of an indented suite to it. */
export function codeEndOf(node: Node): number {
    let last = node;
    for (let child = last.lastChild; child !== null; ) {
        if (isCode(child)) {
            last = child;
            child = last.lastChild;
        } else {
            child = child.previousSibling;
        }
    }
    return last.endIndex;
}

/** Whether `node` is neither trivia nor a placeholder for missing code. */
export function isCode(node: Node): boolean {
    return !TRIVIA.has(node.type) && node.endIndex > node.startIndex;
}

/** The expression without all parentheses around it. */
export function withoutParentheses(expression: Node | undefined): Node | undefined {
    let inner = expression;
    while (inner?.type === 'parenthesized_expression') {
        inner = inner.namedChildren.find(isCode);
    }
    return inner;
}
