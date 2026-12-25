import { containsLine, type LineRange, type SemanticBlock } from '../../core/blocks/models.ts';

/** A block together with the blocks nested in it. */
export interface OutlineNode {
    readonly block: SemanticBlock;
    /** Closest block around this one. */
    readonly parent: OutlineNode | undefined;
    /** Directly nested blocks in the order of their appearance. */
    readonly children: readonly OutlineNode[];
    /** Unique within the file and independent of line numbers, so that it survives edits and most reorderings. */
    readonly id: string;
}

/** A node under construction. */
interface GrowingNode extends OutlineNode {
    readonly children: GrowingNode[];
}

/**
 * Nests `blocks`, ordered by start line and then larger ones first, by containment and returns the outermost ones.
 *
 * Comment-delimited blocks may overlap others without containing them; these end up next to each other.
 */
export function buildOutline(blocks: readonly SemanticBlock[]): readonly OutlineNode[] {
    const roots: GrowingNode[] = [];
    const enclosing: GrowingNode[] = [];
    const occurrences = new Map<string, number>();
    for (const block of blocks) {
        while (enclosing.length > 0 && !encloses(enclosing.at(-1)?.block, block)) {
            enclosing.pop();
        }
        const parent = enclosing.at(-1);
        const name = `${parent?.id ?? ''}/${block.kind}:${block.symbolName ?? block.summary}`;
        const occurrence = occurrences.get(name) ?? 0;
        occurrences.set(name, occurrence + 1);
        const node: GrowingNode = { block, parent, children: [], id: `${name}#${occurrence}` };
        (parent?.children ?? roots).push(node);
        enclosing.push(node);
    }
    return roots;
}

function encloses(outer: SemanticBlock | undefined, inner: SemanticBlock): boolean {
    return outer !== undefined && outer.startLine <= inner.startLine && inner.endLine <= outer.endLine;
}

/** All nodes of `outline`, parents before their children. */
export function* walkOutline(outline: readonly OutlineNode[]): Generator<OutlineNode> {
    for (const node of outline) {
        yield node;
        yield* walkOutline(node.children);
    }
}

/** The innermost node containing `line` and, if given, satisfying `accept`. */
export function innermostNodeAt(
    outline: readonly OutlineNode[],
    line: number,
    accept: (block: SemanticBlock) => boolean = () => true,
): OutlineNode | undefined {
    let innermost: OutlineNode | undefined;
    for (const node of walkOutline(outline)) {
        const isInner = innermost === undefined || linesIn(node.block) <= linesIn(innermost.block);
        if (isInner && containsLine(rangeOf(node.block), line) && accept(node.block)) {
            innermost = node;
        }
    }
    return innermost;
}

function linesIn({ startLine, endLine }: SemanticBlock): number {
    return endLine - startLine;
}

/** The node of the block covering exactly `range`. */
export function nodeCovering(outline: readonly OutlineNode[], range: LineRange): OutlineNode | undefined {
    for (const node of walkOutline(outline)) {
        if (node.block.startLine === range.start && node.block.endLine === range.end) {
            return node;
        }
    }
    return undefined;
}

/** Whether `node` is `ancestor` or nested in it at any depth. */
export function isWithin(node: OutlineNode, ancestor: OutlineNode): boolean {
    for (let current: OutlineNode | undefined = node; current !== undefined; current = current.parent) {
        if (current === ancestor) {
            return true;
        }
    }
    return false;
}

/** Lines covered by `block`. */
export function rangeOf({ startLine, endLine }: SemanticBlock): LineRange {
    return { start: startLine, end: endLine };
}
