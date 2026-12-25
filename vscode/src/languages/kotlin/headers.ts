import { compactLabel } from '../../core/lang/blockFactory.ts';
import { isWhitespace, trimEnd } from '../../core/text.ts';
import type { SyntaxNode } from '../nodes.ts';
import type { KotlinTree } from './syntax.ts';

/**
 * Source text of `declaration` up to `end` on one line, without its own annotations, comments, and the bodies of multi-line
 * lambda arguments. Multi-line parameter lists are joined the way one would write them on a single line.
 */
export function headerOf(tree: KotlinTree, declaration: SyntaxNode, end: number): string {
    const { annotations, modifiers } = tree.prefixOf(declaration);
    let header = modifiers.map((modifier) => `${joinWrappedList(tree.codeBetween(modifier.start, modifier.end))} `).join('');
    let position = declaration.start;

    /** Appends what lies between two nodes: white space, comments, and code hidden from the grammar. */
    const appendGap = (gapEnd: number): void => {
        const code = tree.codeBetween(position, gapEnd, annotations);
        const [first, last] = [tree.text.charAt(position), tree.text.charAt(gapEnd - 1)];
        if (code !== '') {
            header += (isWhitespace(first) ? ' ' : '') + joinWrappedList(code) + (isWhitespace(last) ? ' ' : '');
        } else if (gapEnd > position && !header.endsWith('(')) {
            header += ' ';
        }
        position = Math.max(position, gapEnd);
    };

    const pending = [declaration];
    for (let node = pending.pop(); node !== undefined && node.start < end; node = pending.pop()) {
        const text = tree.textOf(node);
        const isLambda = node.type === 'lambda_literal' && text.includes('\n');
        if (node.children.length > 0 && !isLambda) {
            pending.push(...node.children.toReversed());
            continue;
        }
        appendGap(node.start);
        header = text === ')' ? trimEnd(header).replace(/,$/, '') + text : header + (isLambda ? '{ ... }' : text);
        position = node.end;
    }
    appendGap(end);
    return compactLabel(header, Infinity);
}

/** Removes the white space and the trailing comma within the parentheses of collapsed code. */
function joinWrappedList(code: string): string {
    return code.replace(/\( /g, '(').replace(/,? \)/g, ')');
}
