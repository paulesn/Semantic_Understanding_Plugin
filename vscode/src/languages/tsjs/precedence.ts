import { childIndexOf, type SyntaxNode, type SyntaxTree } from '../nodes.ts';

/** Expressions that begin with an operand and add something to it that binds more tightly than any operator. */
const SUFFIXED: ReadonlySet<string> = new Set([
    ...['call_expression', 'member_expression', 'subscript_expression', 'non_null_expression'],
]);

/** Expressions that end with an operand and could therefore only be suffixed as a whole when put in parentheses. */
const OPERATIONS: ReadonlySet<string> = new Set([
    ...['await_expression', 'binary_expression', 'unary_expression', 'update_expression'],
]);

type MutableNode = { -readonly [Key in keyof SyntaxNode]: SyntaxNode[Key] };

/**
 * Corrects expressions like `await load<User>(id)` and `user && user.address!.city`, which the TypeScript grammar takes for
 * `(await load)<User>(id)` and `(user && user.address)!.city`.
 *
 * Changes the nodes of `tree` in place. Afterwards `tree.nodes` still holds all nodes, but those of corrected expressions no
 * longer in the order of nesting.
 */
export function correctPrecedence(tree: SyntaxTree): void {
    // Children come behind their parents, so that they are done first
    for (const node of tree.nodes.toReversed()) {
        if (SUFFIXED.has(node.type)) {
            moveToLastOperand(node);
        }
    }
}

/** Turns `(a && b).c` into `a && (b.c)` for the node `suffixed` standing for the former, unless it has parentheses. */
function moveToLastOperand(suffixed: MutableNode): void {
    const [operation, ...suffix] = suffixed.children;
    const siblings = suffixed.parent?.children as SyntaxNode[] | undefined;
    const index = childIndexOf(suffixed);
    if (operation === undefined || siblings === undefined || index < 0 || lastOperandOf(operation) === undefined) {
        return;
    }
    const { parent, field, end } = suffixed;
    let innermost: MutableNode = operation;
    let operand: MutableNode = operation;
    for (let next = lastOperandOf(operand); next !== undefined; next = lastOperandOf(operand)) {
        operand.end = end;
        innermost = operand;
        operand = next;
    }

    const outermost: MutableNode = operation;
    siblings[index] = outermost;
    outermost.parent = parent;
    [suffixed.field, operand.field, outermost.field] = [operand.field, operation.field, field];

    suffixed.start = operand.start;
    suffixed.children = [operand, ...suffix];
    operand.parent = suffixed;
    innermost.children = innermost.children.with(-1, suffixed);
    suffixed.parent = innermost;
}

/** The operand at the end of `node`, if it is an operation. */
function lastOperandOf(node: SyntaxNode): SyntaxNode | undefined {
    const last = OPERATIONS.has(node.type) ? node.children.at(-1) : undefined;
    return last?.isNamed === true ? last : undefined;
}
