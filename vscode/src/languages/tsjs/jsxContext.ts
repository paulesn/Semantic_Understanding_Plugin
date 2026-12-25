import { firstChild, type SyntaxNode, type SyntaxTree } from '../nodes.ts';

/** The nodes of each tree that enclose all of its JSX, in source order and disjoint. */
const jsxRoots = new WeakMap<SyntaxTree, readonly SyntaxNode[]>();

const TAGS: ReadonlySet<string> = new Set(['jsx_opening_element', 'jsx_closing_element', 'jsx_self_closing_element']);

/**
 * Whether text inserted at `offset` ends up between the tags of a JSX element or fragment, where text like `// note` would
 * be rendered and comments must be written as `{/* ... *\/}`, as opposed to the surrounding JavaScript, JSX tags with their
 * attributes, and embedded `{expression}`s.
 */
export function isInJsxChildren(tree: SyntaxTree, offset: number): boolean {
    let child: SyntaxNode | undefined;
    let node = innermostAround(lastStartingBefore(jsxRootsOf(tree), offset), offset);
    while (node !== undefined) {
        if (node.type === 'jsx_element') {
            return isBetweenTags(node, offset);
        }
        const isText = child === undefined || child.type === 'jsx_text';
        if (node.type === 'ERROR' && isText && isBehindOpenTag(node, offset)) {
            return true;
        }
        if (node.type === 'jsx_expression' || TAGS.has(node.type)) {
            return false;
        }
        child = node;
        node = node.parent;
    }
    return false;
}

function jsxRootsOf(tree: SyntaxTree): readonly SyntaxNode[] {
    let roots = jsxRoots.get(tree);
    if (roots === undefined) {
        const found: SyntaxNode[] = [];
        for (const node of tree.nodes) {
            const isJsx = node.type === 'jsx_element' || (node.type === 'ERROR' && firstChild(node, 'jsx_opening_element') !== undefined);
            if (isJsx && node.start >= (found.at(-1)?.end ?? 0)) {
                found.push(node);
            }
        }
        roots = found;
        jsxRoots.set(tree, roots);
    }
    return roots;
}

/**
 * The innermost node in `root` beginning before and ending behind `offset`; one starting right there comes after inserted
 * text.
 */
function innermostAround(root: SyntaxNode | undefined, offset: number): SyntaxNode | undefined {
    let innermost: SyntaxNode | undefined;
    let candidate = root;
    while (candidate !== undefined && offset < candidate.end) {
        innermost = candidate;
        candidate = lastStartingBefore(candidate.children, offset);
    }
    return innermost;
}

/** The last of the `nodes`, which are in source order, starting before `offset`. */
function lastStartingBefore(nodes: readonly SyntaxNode[], offset: number): SyntaxNode | undefined {
    let low = 0;
    let high = nodes.length;
    while (low < high) {
        const middle = (low + high) >> 1;
        if ((nodes[middle]?.start ?? 0) < offset) {
            low = middle + 1;
        } else {
            high = middle;
        }
    }
    return nodes[low - 1];
}

function isBetweenTags(element: SyntaxNode, offset: number): boolean {
    const opening = firstChild(element, 'jsx_opening_element');
    const closing = element.children.findLast((child) => child.type === 'jsx_closing_element');
    return opening !== undefined && opening.end <= offset && (closing === undefined || offset <= closing.start);
}

/** Whether a tag in front of `offset` has not been closed, which leaves its content without an element around it. */
function isBehindOpenTag(error: SyntaxNode, offset: number): boolean {
    let level = 0;
    for (const child of error.children) {
        if (child.end > offset) {
            break;
        }
        if (child.type === 'jsx_opening_element') {
            level++;
        } else if (child.type === 'jsx_closing_element') {
            level = Math.max(level - 1, 0);
        }
    }
    return level > 0;
}
