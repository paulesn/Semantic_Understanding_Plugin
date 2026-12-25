import { type Node, Parser, type Tree } from 'web-tree-sitter';
import type { OffsetRange } from '../core/lang/languageSupport.ts';
import type { ParsedSource } from '../core/source.ts';
import { collapseWhitespace, isBlank, trim } from '../core/text.ts';
import { parseText } from './treeSitter.ts';

/**
 * Calls `visit` for the named nodes of the given `types` below and including `root`, in source order and parents first.
 * `parentType` spares the search for the parent, which takes the longer the deeper `node` is nested. Does not recurse, so
 * arbitrarily deep nesting is fine.
 */
export function visitNodes(root: Node, types: ReadonlySet<string>, visit: (node: Node, parentType: string | undefined) => void): void {
    const cursor = root.walk();
    const ancestors: string[] = [];
    try {
        while (true) {
            const type = cursor.nodeType;
            // Keywords are anonymous nodes and may share their type with the construct they introduce
            if (types.has(type) && cursor.nodeIsNamed) {
                visit(cursor.currentNode, ancestors.at(-1));
            }
            if (cursor.gotoFirstChild()) {
                ancestors.push(type);
                continue;
            }
            while (!cursor.gotoNextSibling()) {
                if (!cursor.gotoParent()) {
                    return;
                }
                ancestors.pop();
            }
        }
    } finally {
        cursor.delete();
    }
}

/** First direct child of one of the given `types`, which may be keywords or punctuation. */
export function childOfType(node: Node, ...types: readonly string[]): Node | undefined {
    return node.children.find((child) => types.includes(child.type));
}

/** Child in the grammar field `name`. */
export function fieldOf(node: Node | undefined, name: string): Node | undefined {
    return node?.childForFieldName(name) ?? undefined;
}

/** Node copied out of the parser's memory. Unlike the parser's nodes, it can be compared with `===`. */
export interface SyntaxNode {
    readonly type: string;
    /** Whether the node stands for a rule of the grammar, as opposed to a keyword or punctuation. */
    readonly isNamed: boolean;
    /** Grammar field of the parent holding this node. */
    readonly field: string | undefined;
    readonly start: number;
    readonly end: number;
    readonly parent: SyntaxNode | undefined;
    readonly children: readonly SyntaxNode[];
}

/**
 * Syntax tree without comments, for languages that look at the surroundings of most nodes. The parser finds the parent of
 * a node by descending from the root; here all directions are cheap, and the tree outlives that of the parser.
 */
export class SyntaxTree {
    readonly text: string;
    /** All nodes in source order, parents first. */
    readonly nodes: readonly SyntaxNode[];
    /** All comments in source order. */
    readonly comments: readonly OffsetRange[];

    /**
     * @param text Text that `root` was parsed from, or one of equal length that nodes should refer to.
     * @param commentsOrTypes Types of the nodes that are comments, or the comments if the tree does not contain them.
     */
    constructor(text: string, root: Node, commentsOrTypes: ReadonlySet<string> | readonly OffsetRange[]) {
        this.text = text;
        const nodes: MutableNode[] = [];
        const comments: OffsetRange[] = [];
        const commentTypes = commentsOrTypes instanceof Set ? commentsOrTypes : undefined;
        const cursor = root.walk();
        try {
            let parent: MutableNode | undefined;
            for (let isDone = false; !isDone; ) {
                const node: MutableNode = {
                    type: cursor.nodeType,
                    isNamed: cursor.nodeIsNamed,
                    field: cursor.currentFieldName ?? undefined,
                    start: cursor.startIndex,
                    end: cursor.endIndex,
                    parent,
                    children: [],
                };
                const isComment = node.isNamed && commentTypes?.has(node.type) === true;
                if (isComment) {
                    comments.push(node);
                } else {
                    nodes.push(node);
                    parent?.children.push(node);
                    if (cursor.gotoFirstChild()) {
                        parent = node;
                        continue;
                    }
                }
                while (!cursor.gotoNextSibling()) {
                    parent = parent?.parent;
                    if (!cursor.gotoParent()) {
                        isDone = true;
                        break;
                    }
                }
            }
        } finally {
            cursor.delete();
        }
        excludeOuterComments(nodes, comments);
        this.nodes = nodes;
        this.comments = Array.isArray(commentsOrTypes) ? commentsOrTypes : comments;
    }

    /** Source text of `node`. */
    textOf(node: OffsetRange): string {
        return this.text.slice(node.start, node.end);
    }

    /** Source text from `start` to `end` without comments and the `skipped` ranges, with white space collapsed. */
    codeBetween(start: number, end: number, skipped: readonly OffsetRange[] = []): string {
        const omitted = [...skipped, ...this.commentsWithin(start, end)].sort((a, b) => a.start - b.start);
        let code = '';
        let position = start;
        for (const range of omitted) {
            if (range.end > position && range.start < end) {
                code += `${this.text.slice(position, Math.max(range.start, position))} `;
                position = range.end;
            }
        }
        return trim(collapseWhitespace(code + this.text.slice(position, Math.max(position, end))));
    }

    /** `codeBetween` for all of `node`. */
    codeOf(node: SyntaxNode): string {
        return this.codeBetween(node.start, node.end);
    }

    /** Comments with nothing but white space between them and up to `offset`, nearest first. */
    commentsBefore(offset: number): OffsetRange[] {
        const found: OffsetRange[] = [];
        let position = offset;
        for (let i = this.#firstCommentAfter(offset) - 1; i >= 0; i--) {
            const comment = this.comments[i];
            if (comment === undefined || !isBlank(this.text.slice(comment.end, position))) {
                break;
            }
            found.push(comment);
            position = comment.start;
        }
        return found;
    }

    /** Comments overlapping the text from `start` to `end`. */
    commentsWithin(start: number, end: number): OffsetRange[] {
        const found: OffsetRange[] = [];
        for (let i = this.#firstCommentAfter(start); i < this.comments.length; i++) {
            const comment = this.comments[i];
            if (comment === undefined || comment.start >= end) {
                break;
            }
            found.push(comment);
        }
        return found;
    }

    /** Index of the first comment ending behind `offset`. */
    #firstCommentAfter(offset: number): number {
        let low = 0;
        let high = this.comments.length;
        while (low < high) {
            const middle = (low + high) >> 1;
            if ((this.comments[middle]?.end ?? 0) <= offset) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }
}

interface MutableNode extends SyntaxNode {
    start: number;
    end: number;
    readonly parent: MutableNode | undefined;
    readonly children: MutableNode[];
}

/** Shrinks nodes that begin or end with a comment, which happens where the parser recovered from an error. */
function excludeOuterComments(nodes: readonly MutableNode[], comments: readonly OffsetRange[]): void {
    if (comments.length === 0) {
        return;
    }
    const starts = new Set(comments.map((comment) => comment.start));
    const ends = new Set(comments.map((comment) => comment.end));
    // Children come behind their parents, so that they are done first
    for (const node of nodes.toReversed()) {
        const [first, last] = [node.children[0], node.children.at(-1)];
        if (first !== undefined && starts.has(node.start)) {
            node.start = first.start;
        }
        if (last !== undefined && ends.has(node.end)) {
            node.end = last.end;
        }
    }
}

/** First child in the grammar field `name`. */
export function childInField(node: SyntaxNode | undefined, name: string): SyntaxNode | undefined {
    return node?.children.find((child) => child.field === name);
}

/** First child of one of the given `types`, which may be keywords or punctuation. */
export function firstChild(node: SyntaxNode | undefined, ...types: readonly string[]): SyntaxNode | undefined {
    return node?.children.find((child) => types.includes(child.type));
}

/**
 * Parses `text`, a rewritten version of `source` with the same length, by the grammar of `source`. Rewriting helps with
 * syntax that the grammar does not know. The caller owns the tree and must `delete()` it.
 */
export function parseRewritten(source: ParsedSource, text: string): Tree | undefined {
    const parser = new Parser();
    try {
        parser.setLanguage(source.root.tree.language);
        return parseText(parser, text);
    } finally {
        parser.delete();
    }
}

/** Position of `node` among the children of its parent, or -1 if it has none. */
export function childIndexOf(node: SyntaxNode): number {
    const siblings = node.parent?.children ?? [];
    let low = 0;
    let high = siblings.length;
    while (low < high) {
        const middle = (low + high) >> 1;
        if ((siblings[middle]?.start ?? 0) < node.start) {
            low = middle + 1;
        } else {
            high = middle;
        }
    }
    // Tokens inserted by the parser's error recovery are empty and may start at the same offset
    return siblings.indexOf(node, low);
}
