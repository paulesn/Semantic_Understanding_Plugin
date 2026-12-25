import type { OffsetRange } from '../../core/lang/languageSupport.ts';
import type { ParsedSource } from '../../core/source.ts';
import { collapseWhitespace, ellipsized, trim } from '../../core/text.ts';
import { childIndexOf, childInField, type SyntaxNode, SyntaxTree } from '../nodes.ts';
import { correctPrecedence } from './precedence.ts';

const COMMENT_TYPES: ReadonlySet<string> = new Set(['comment', 'html_comment']);

/** Joining wrapped code removes at most two characters per remaining one, so this many are enough to fill a label. */
const RAW_CHARS_PER_LABEL_CHAR = 4;

/** Blocks, exit points, and the comment syntax are requested separately for each version of a document. */
const trees = new WeakMap<ParsedSource, SyntaxTree>();

/** The syntax tree of `source` without comments and with known mistakes of the parser corrected. */
export function syntaxTreeOf(source: ParsedSource): SyntaxTree {
    let tree = trees.get(source);
    if (tree === undefined) {
        tree = new SyntaxTree(source.text, source.root, COMMENT_TYPES);
        correctPrecedence(tree);
        trees.set(source, tree);
    }
    return tree;
}

// region Text

/**
 * Source between the offsets of `range` on one line, clipped to `maxLength` characters.
 *
 * Comments and the `skipped` ranges are left out, and lists wrapped over several lines are joined the way one would write
 * them on a single line: `f(\n    a,\n    b,\n)` becomes `f(a, b)`.
 */
export function codeText(tree: SyntaxTree, range: OffsetRange, maxLength: number, skipped: readonly OffsetRange[] = []): string {
    const { start, end } = range;
    const maxRawLength = maxLength * RAW_CHARS_PER_LABEL_CHAR;
    // Labels are short, but what they stand for may be most of the file
    for (let length = 2 * maxRawLength; ; length *= 4) {
        const isComplete = start + length >= end;
        const code = tree.codeBetween(start, isComplete ? end : start + length, skipped);
        if (isComplete || code.length > maxRawLength) {
            return ellipsized(joinWrappedCode(code), maxLength);
        }
    }
}

/** Collapses the white space of `source` and removes the padding and trailing commas of wrapped lists. */
export function joinWrappedCode(source: string): string {
    return trim(
        collapseWhitespace(source)
            .replace(/([([]) /g, '$1')
            .replace(/,? ?([)\]])/g, '$1')
            .replaceAll(', }', ' }'),
    );
}

/** Name written by `node`, without the quotes of a string or the like. */
export function nameText(tree: SyntaxTree, node: SyntaxNode): string {
    return withoutQuotes(tree.textOf(node));
}

/** `text` without quotation marks around it. */
export function withoutQuotes(text: string): string {
    return text.replace(/^['"]+|['"]+$/g, '');
}

/** Last segment of the reference written as `target`: `handler` for `this.handler`. */
export function lastSegment(target: string): string {
    return target.slice(target.lastIndexOf('.') + 1);
}

// endregion

// region Classification

/** Node known to be of one of the types `T`. */
type NodeOfType<T extends string> = SyntaxNode & { readonly type: T };

type FunctionExpression = NodeOfType<'arrow_function' | 'function_expression' | 'generator_function'>;
type Call = NodeOfType<'call_expression' | 'new_expression'>;
type Reference = NodeOfType<'identifier' | 'undefined' | 'member_expression'>;

/** Functions that are declarations rather than values; signatures have no body. */
const FUNCTION_DECLARATIONS: ReadonlySet<string> = new Set([
    ...['function_declaration', 'generator_function_declaration', 'method_definition', 'function_signature'],
    ...['method_signature', 'abstract_method_signature'],
]);
const TYPE_ASSERTIONS: ReadonlySet<string> = new Set(['as_expression', 'satisfies_expression', 'non_null_expression', 'type_assertion']);

/** Whether `node` is a function with or without a body: a declaration, a method, or an expression. */
export function isFunction(node: SyntaxNode): boolean {
    return FUNCTION_DECLARATIONS.has(node.type) || isFunctionExpression(node);
}

/** Whether `node` is a function used as a value. */
export function isFunctionExpression(node: SyntaxNode | undefined): node is FunctionExpression {
    return node?.type === 'arrow_function' || node?.type === 'function_expression' || node?.type === 'generator_function';
}

/** Whether `node` is an element or fragment of JSX. */
export function isJsx(node: SyntaxNode): boolean {
    return node.type === 'jsx_element' || node.type === 'jsx_self_closing_element' || node.type === 'jsx_fragment';
}

/** Whether `node` only wraps an expression in parentheses or a type assertion. */
export function isParenthesesOrAssertion(node: SyntaxNode): boolean {
    return node.type === 'parenthesized_expression' || TYPE_ASSERTIONS.has(node.type);
}

/** The expression inside of parentheses and type assertions, or `expression` itself. */
export function unwrapped(expression: SyntaxNode): SyntaxNode {
    let current = expression;
    while (isParenthesesOrAssertion(current)) {
        // `<Type>value` is the only assertion with the type in front
        const inner = current.type === 'type_assertion' ? current.children.at(-1) : current.children.find((child) => child.isNamed);
        if (inner?.isNamed !== true) {
            break;
        }
        current = inner;
    }
    return current;
}

// endregion

// region References and calls

/** Whether `node` is a name or a member of something: `user`, `user.name`, `user?.name`. */
export function isReference(node: SyntaxNode | undefined): node is Reference {
    return node?.type === 'identifier' || node?.type === 'undefined' || node?.type === 'member_expression';
}

/** What the reference `node` is looked up on, or `undefined` for a plain name. */
export function qualifierOf(node: SyntaxNode): SyntaxNode | undefined {
    return childInField(node, 'object');
}

/** Last segment of the reference `node`: `useState` for `React.useState`. */
export function referenceName(tree: SyntaxTree, node: SyntaxNode | undefined): string | undefined {
    if (!isReference(node)) {
        return undefined;
    }
    const name = node.type === 'member_expression' ? childInField(node, 'property') : node;
    return name && tree.textOf(name);
}

/** Whether `node` calls a function with a template literal: `` css`color: red` ``. */
export function isTaggedTemplate(node: SyntaxNode): boolean {
    return node.type === 'call_expression' && childInField(node, 'arguments')?.type === 'template_string';
}

/** Whether `node` is a call with parentheses or the creation of an object. */
export function isCall(node: SyntaxNode | undefined): node is Call {
    return node?.type === 'new_expression' || (node?.type === 'call_expression' && !isTaggedTemplate(node));
}

/** The called function, class, or template tag. */
export function calleeOf(call: SyntaxNode): SyntaxNode | undefined {
    return childInField(call, 'function') ?? childInField(call, 'constructor');
}

/** Last segment of the called function's name: `useState` for `React.useState(...)`. */
export function calleeName(tree: SyntaxTree, call: SyntaxNode): string | undefined {
    return referenceName(tree, calleeOf(call));
}

/** Arguments of `call` in source order. */
export function argumentsOf(call: SyntaxNode): readonly SyntaxNode[] {
    const list = childInField(call, 'arguments');
    return list?.type === 'arguments' ? list.children.filter((child) => child.isNamed) : [];
}

// endregion

// region Declarations

/** Source range and decorators of a declaration, including what wraps its node in the syntax tree. */
export interface Extent extends OffsetRange {
    /** Offset of the first token behind the decorators. */
    readonly keywordStart: number;
    /** Decorators of the declaration itself, not those of its members or parameters. */
    readonly decorators: readonly SyntaxNode[];
}

/**
 * The declaration or statement `node` together with its `export` and `declare` modifiers and decorators, some of which the
 * parser places around or in front of the node.
 */
export function extentOf(node: SyntaxNode): Extent {
    let outermost = node;
    const decorators = [...decoratorsBefore(node), ...decoratorsIn(node)];
    for (let parent = node.parent; parent !== undefined && isDeclarationWrapper(parent, outermost); parent = parent.parent) {
        decorators.unshift(...decoratorsIn(parent));
        outermost = parent;
    }
    const start = Math.min(outermost.start, decorators[0]?.start ?? outermost.start);
    const keyword = outermost.children.find((child) => child.type !== 'decorator') ?? outermost;
    return { start, end: outermost.end, keywordStart: keyword.start, decorators };
}

function isDeclarationWrapper(parent: SyntaxNode, declaration: SyntaxNode): boolean {
    switch (parent.type) {
        case 'export_statement':
            return declaration.field === 'declaration' || declaration.field === 'value';
        case 'ambient_declaration':
            return true;
        case 'expression_statement':
            // The parser takes `namespace A { }` for an expression
            return declaration.type === 'internal_module';
        default:
            return false;
    }
}

function decoratorsIn(node: SyntaxNode): SyntaxNode[] {
    return node.children.filter((child) => child.type === 'decorator');
}

/** Decorators of the method `node`, which are its siblings in the syntax tree. */
export function decoratorsBefore(node: SyntaxNode): SyntaxNode[] {
    if (node.parent?.type !== 'class_body') {
        return [];
    }
    const end = childIndexOf(node);
    let start = end;
    while (node.parent.children[start - 1]?.type === 'decorator') {
        start--;
    }
    return node.parent.children.slice(start, end);
}

// endregion
