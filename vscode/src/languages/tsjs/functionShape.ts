import { childInField, firstChild, type SyntaxNode, type SyntaxTree } from '../nodes.ts';
import { isFunctionExpression } from './syntax.ts';

/**
 * A function split into signature and body. Curried arrow functions (`(store) => (next) => { ... }`) count as a single
 * function whose signature ends at the last arrow.
 */
export interface FunctionShape {
    /** Offset where the signature ends, excluding the arrow. */
    readonly signatureEnd: number;
    readonly body: SyntaxNode;
    /** Whether an arrow separates signature and body. */
    readonly isArrow: boolean;
    readonly hasBlockBody: boolean;
    /** The nested functions covered by this one. */
    readonly curried: readonly SyntaxNode[];
}

/** Returns `undefined` for functions without a body: overloads, abstract methods, and incomplete code. */
export function functionShapeOf(node: SyntaxNode): FunctionShape | undefined {
    const curried: SyntaxNode[] = [];
    let current = node;
    for (;;) {
        const body = childInField(current, 'body');
        if (body === undefined) {
            return undefined;
        }
        const arrow = firstChild(current, '=>');
        if (arrow === undefined || !isFunctionExpression(body)) {
            const signatureEnd = (arrow ?? body).start;
            return { signatureEnd, body, isArrow: arrow !== undefined, hasBlockBody: body.type === 'statement_block', curried };
        }
        curried.push(body);
        current = body;
    }
}

/** Offset of the bracket that the body of `node` starts with, or `undefined` for a body like `a + b`. */
export function bodyBracketOffset(tree: SyntaxTree, node: SyntaxNode): number | undefined {
    const start = functionShapeOf(node)?.body.start;
    return start !== undefined && /[{([]/.test(tree.text.charAt(start)) ? start : undefined;
}
