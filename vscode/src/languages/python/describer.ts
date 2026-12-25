import type { Node } from 'web-tree-sitter';
import type { SemanticBlockKind } from '../../core/blocks/models.ts';
import type { ExtractedAnnotation } from '../../core/lang/annotationBadges.ts';
import { compactLabel } from '../../core/lang/blockFactory.ts';
import type { OffsetRange } from '../../core/lang/languageSupport.ts';
import type { ParsedSource } from '../../core/source.ts';
import { ellipsized, trimEnd } from '../../core/text.ts';
import { childOfType, fieldOf } from '../nodes.ts';
import { codeEndOf, codeText, isCode, withoutParentheses } from './codeText.ts';

const CONDITION_LENGTH = 40;
const GUARD_LENGTH = 24;
const LOOP_TARGET_LENGTH = 24;
const LOOP_SOURCE_LENGTH = 32;
const HEAD_LENGTH = 60;
const RESOURCE_LENGTH = 40;
const DECORATOR_LENGTH = 40;
const DECORATOR_FULL_LENGTH = 200;
const PARAMETERS_LENGTH = 32;
const CHAIN_BASE_LENGTH = 24;
const CHAIN_LENGTH = 60;

const MIN_CHAIN_LINES = 3;
const MIN_CHAIN_CALLS = 2;
const MIN_LITERAL_LINES = 5;

/** Types of all nodes that `describe` can turn into a block. */
export const BLOCK_TYPES: ReadonlySet<string> = new Set([
    'function_definition', 'class_definition',
    'if_statement', 'match_statement', 'case_clause', 'for_statement', 'while_statement', 'else_clause',
    'try_statement', 'except_clause', 'finally_clause', 'with_statement',
    'list_comprehension', 'set_comprehension', 'dictionary_comprehension', 'generator_expression',
    'lambda', 'assignment', 'call', 'attribute', 'subscript',
]);

/** Expressions that are valid in a `with` statement only when parenthesized. */
const NEEDS_PARENTHESES: ReadonlySet<string> = new Set(['yield', 'named_expression']);

/** What a Python construct contributes to its block, before lines and comments are attached. */
export interface PythonBlockSpec {
    readonly kind: SemanticBlockKind;
    /** Summary shown while the block has no description of its own. */
    readonly label: string;
    /** Code covered by the block, starting at the first decorator of a declaration. */
    readonly range: OffsetRange;
    readonly details: readonly string[];
    /** Whether the block ends with an indented suite, and thus with the comments trailing it. */
    readonly ownsSuite: boolean;
    /** Additional parts of functions and classes. */
    readonly declaration?: PythonDeclaration;
}

/** Parts of a function or class that other blocks do not have. */
export interface PythonDeclaration {
    readonly name: string;
    /** Signature up to the colon, without decorators. */
    readonly header: string;
    /** Start of the signature (`async`, `def`, or `class`). */
    readonly keywordOffset: number;
    readonly decorators: readonly ExtractedAnnotation[];
    /** Token ending the signature; missing in incomplete code. */
    readonly colon: Node | undefined;
    readonly firstStatement: Node | undefined;
    /** The string literal documenting the declaration. */
    readonly docstring: Node | undefined;
}

/** Item of a `with` statement: `expression as target`. */
export interface WithItem {
    readonly node: Node;
    readonly expression: Node | undefined;
    readonly target: Node | undefined;
}

/** Decides which Python syntax nodes are semantic blocks, and how they are categorized and labelled. */
export class PythonBlockDescriber {
    readonly #source: ParsedSource;

    constructor(source: ParsedSource) {
        this.#source = source;
    }

    /** Describes `node`, or returns `undefined` when it is not a block. Suites on a single line are included. */
    describe(node: Node): PythonBlockSpec | undefined {
        switch (node.type) {
            case 'function_definition':
                return this.#declaration(node, 'FUNCTION', (name) => `${childOfType(node, 'async') ? 'async def' : 'def'} ${name}(...)`);
            case 'class_definition':
                return this.#declaration(node, 'TYPE', (name) => `class ${name}`);
            case 'if_statement':
                // Its `elif` and `else` parts belong to the statement
                return controlFlow(node, `if ${this.#label(unwrapped(fieldOf(node, 'condition')))}`);
            case 'match_statement':
                return controlFlow(node, `match ${this.#label(...childrenBetween(node, ['match'], [':']))}`);
            case 'case_clause': {
                const guard = fieldOf(node, 'guard')?.namedChildren.find(isCode);
                const suffix = guard === undefined ? '' : ` if ${this.#clipped([guard], GUARD_LENGTH)}`;
                return controlFlow(node, `case ${this.#label(...childrenBetween(node, ['case'], ['if_clause', ':']))}${suffix}`);
            }
            case 'for_statement': {
                const target = this.#clipped([fieldOf(node, 'left')], LOOP_TARGET_LENGTH);
                const source = this.#clipped([fieldOf(node, 'right')], LOOP_SOURCE_LENGTH);
                return suite(node, 'LOOP', `${childOfType(node, 'async') ? 'async ' : ''}for ${target} in ${source}`);
            }
            case 'while_statement':
                return suite(node, 'LOOP', `while ${this.#label(unwrapped(fieldOf(node, 'condition')))}`);
            case 'else_clause':
                return describeElse(node);
            case 'try_statement':
                return this.#tryStatement(node);
            case 'except_clause':
                return suite(node, 'ERROR', this.#exceptHead(node));
            case 'finally_clause':
                return suite(node, 'ERROR', 'finally');
            case 'with_statement':
                return this.#withStatement(node);
            case 'list_comprehension':
            case 'set_comprehension':
            case 'dictionary_comprehension':
            case 'generator_expression':
                return this.#comprehension(node);
            case 'lambda':
                return this.#lambda(node);
            case 'assignment':
                return this.#literalAssignment(node);
            case 'call':
            case 'attribute':
            case 'subscript':
                return this.#pipeline(node);
            default:
                return undefined;
        }
    }

    #declaration(node: Node, kind: SemanticBlockKind, labelOf: (name: string) => string): PythonBlockSpec | undefined {
        const name = this.#codeText(fieldOf(node, 'name'));
        if (name === '') {
            return undefined;
        }
        const wrapper = node.parent?.type === 'decorated_definition' ? node.parent : undefined;
        const decorators = wrapper?.children.filter((child) => child.type === 'decorator') ?? [];
        const firstStatement = fieldOf(node, 'body')?.namedChildren.find(isCode);
        return {
            ...suite(node, kind, labelOf(name)),
            range: { start: decorators[0]?.startIndex ?? node.startIndex, end: codeEndOf(node) },
            declaration: {
                name,
                header: this.#codeText(...childrenBetween(node, [], [':', 'block'])),
                keywordOffset: node.startIndex,
                decorators: this.#badges(decorators),
                colon: childOfType(node, ':'),
                firstStatement,
                docstring: this.#docstringOf(firstStatement),
            },
        };
    }

    /** Formatted strings, bytes, and concatenated literals are ordinary expressions without the meaning of a docstring. */
    #docstringOf(statement: Node | undefined): Node | undefined {
        const expressions = statement?.type === 'expression_statement' ? statement.children.filter(isCode) : [];
        const [literal] = expressions;
        if (expressions.length !== 1 || literal?.type !== 'string') {
            return undefined;
        }
        return /[bft]/i.test(this.#codeText(childOfType(literal, 'string_start'))) ? undefined : literal;
    }

    #badges(decorators: readonly Node[]): ExtractedAnnotation[] {
        const badges = new Map<string, ExtractedAnnotation>();
        for (const decorator of decorators) {
            const expression = decorator.namedChildren.find(isCode);
            const name = expression?.type === 'call' ? calleeOf(expression) : expression;
            const full = ellipsized(this.#codeText(decorator), DECORATOR_FULL_LENGTH);
            if (!badges.has(full)) {
                badges.set(full, { compact: `@${this.#clipped([name], DECORATOR_LENGTH)}`, full });
            }
        }
        return [...badges.values()];
    }

    #tryStatement(node: Node): PythonBlockSpec {
        const handlers = node.children.filter((child) => child.type === 'except_clause');
        const clauses = ['try'];
        if (handlers.length > 0) {
            clauses.push('except');
        }
        if (childOfType(node, 'finally_clause') !== undefined) {
            clauses.push('finally');
        }
        const caught = new Set(
            handlers.flatMap((handler) => {
                const { types } = this.#caughtBy(handler);
                return types.length === 0 ? ['BaseException'] : types; // What a bare `except:` amounts to
            }),
        );
        return suite(node, 'ERROR', clauses.join(' / '), caught.size === 0 ? [] : [`Catches: ${[...caught].join(', ')}`]);
    }

    /** The exception types caught by an `except` clause, and how they are written. */
    #caughtBy(clause: Node): { readonly types: readonly string[]; readonly isParenthesized: boolean; readonly target: Node | undefined } {
        const values = clause.childrenForFieldName('value');
        const [first] = values;
        // `except A, B as e` is not valid, so only a single type or tuple can have a target
        const { expression, target } = first === undefined ? { expression: undefined, target: undefined } : splitAsPattern(first);
        const type = withoutParentheses(expression);
        const listed = values.length > 1 ? values : type?.type === 'tuple' ? type.namedChildren.filter(isCode) : type === undefined ? [] : [type];
        return {
            types: listed.map((value) => this.#codeText(value)),
            isParenthesized: values.length === 1 && listed.length > 0 && expression !== undefined && isParenthesized(expression),
            target,
        };
    }

    #exceptHead(clause: Node): string {
        const { types, isParenthesized: hasParentheses, target } = this.#caughtBy(clause);
        let head = childOfType(clause, '*') === undefined ? 'except' : 'except*';
        if (types.length > 0) {
            head += hasParentheses ? ` (${types.join(', ')})` : ` ${types.join(', ')}`;
        }
        if (target !== undefined) {
            head += ` as ${this.#codeText(target)}`;
        }
        return compactLabel(head, HEAD_LENGTH);
    }

    #withStatement(node: Node): PythonBlockSpec {
        const items = withItemsOf(node);
        const managed = items.map(({ target, expression }) => this.#clipped([target ?? expression], RESOURCE_LENGTH));
        const heads = items.map((item) => this.#codeText(item.node)).join(', ');
        return suite(
            node,
            'RESOURCE',
            `${childOfType(node, 'async') ? 'async with' : 'with'} ${compactLabel(heads, HEAD_LENGTH)}`,
            managed.length === 0 ? [] : [`Manages: ${managed.join(', ')}`],
        );
    }

    #comprehension(node: Node): PythonBlockSpec | undefined {
        if (!this.#spansLines(node, 2)) {
            return undefined;
        }
        // `sum(x for x in xs)`: the generator borrows the parentheses of the call, which is the more telling block
        const call = node.type === 'generator_expression' && node.parent?.type === 'call' ? node.parent : undefined;
        const clauses: string[] = [];
        for (const child of node.namedChildren) {
            const clause = this.#comprehensionClause(child);
            if (clause !== undefined && clause !== clauses.at(-1)) {
                clauses.push(clause);
            }
        }
        const contents = clauses.join(' ');
        const label = {
            list_comprehension: `[… ${contents}]`,
            set_comprehension: `{… ${contents}}`,
            dictionary_comprehension: `{…: … ${contents}}`,
        }[node.type];
        return expression(call ?? node, 'TRANSFORM', label ?? `${call ? this.#label(calleeOf(call)) : ''}(… ${contents})`);
    }

    #comprehensionClause(node: Node): string | undefined {
        if (node.type === 'if_clause') {
            return 'if …';
        }
        if (node.type !== 'for_in_clause') {
            return undefined;
        }
        // The label continues behind clipped code, so it is marked
        const target = ellipsized(this.#codeText(fieldOf(node, 'left')), LOOP_TARGET_LENGTH);
        const source = ellipsized(this.#codeText(fieldOf(node, 'right')), LOOP_SOURCE_LENGTH);
        return `${childOfType(node, 'async') ? 'async ' : ''}for ${target} in ${source}`;
    }

    #lambda(node: Node): PythonBlockSpec | undefined {
        if (!this.#spansLines(node, 2)) {
            return undefined;
        }
        const parameters = this.#clipped([fieldOf(node, 'parameters')], PARAMETERS_LENGTH, '');
        return expression(node, 'CLOSURE', `${trimEnd(`lambda ${parameters}`)}: …`);
    }

    /** Large literals such as `CONFIG = {...}` or `urlpatterns = [...]`. */
    #literalAssignment(node: Node): PythonBlockSpec | undefined {
        // `a = b = {...}` is an assignment within an assignment
        if (node.parent?.type === 'assignment') {
            return undefined;
        }
        let assignment = node;
        let value = fieldOf(node, 'right');
        while (value?.type === 'assignment') {
            assignment = value;
            value = fieldOf(value, 'right');
        }
        const target = fieldOf(assignment, 'left');
        const literal = withoutParentheses(value);
        if (target === undefined || literal === undefined || !['identifier', 'attribute'].includes(target.type)) {
            return undefined;
        }
        if (!['dictionary', 'list'].includes(literal.type) || !this.#spansLines(literal, MIN_LITERAL_LINES)) {
            return undefined;
        }
        return expression(node, 'DSL', `${this.#label(target)} = ${literal.type === 'list' ? '[…]' : '{…}'}`);
    }

    /**
     * Describes a chain such as `df.query(..).groupby(..)["price"].mean()`. Only the outermost link of a chain is a block;
     * the remaining links are its receivers. A single call with wrapped arguments, as in
     * `logging.getLogger(__name__).info(...)`, is not a pipeline: its methods are called on different lines.
     */
    #pipeline(outermost: Node): PythonBlockSpec | undefined {
        if (!this.#spansLines(outermost, MIN_CHAIN_LINES) || isReceiver(outermost)) {
            return undefined;
        }
        const links: string[] = [];
        const callLines: number[] = [];
        let receiver: Node | undefined = outermost;
        while (receiver !== undefined) {
            if (receiver.type === 'call') {
                links.push('()');
                receiver = calleeOf(receiver);
                const method = receiver?.type === 'attribute' ? fieldOf(receiver, 'attribute') : undefined;
                if (method !== undefined) {
                    callLines.push(this.#source.lineAt(method.startIndex));
                }
            } else if (receiver.type === 'attribute') {
                links.push(`.${this.#codeText(fieldOf(receiver, 'attribute'))}`);
                receiver = fieldOf(receiver, 'object');
            } else if (receiver.type === 'subscript') {
                links.push('[…]');
                receiver = fieldOf(receiver, 'value');
            } else {
                break;
            }
        }
        if (callLines.length < MIN_CHAIN_CALLS || new Set(callLines).size < 2) {
            return undefined;
        }
        const base = this.#codeText(receiver);
        // Clipping `(await session.execute(query))` in the middle would leave its parentheses open
        const start = base === '' || base.length > CHAIN_BASE_LENGTH ? '(…)' : base;
        return expression(outermost, 'TRANSFORM', compactLabel(start + links.reverse().join(''), CHAIN_LENGTH));
    }

    #spansLines(node: Node, minLines: number): boolean {
        return this.#source.lineAt(node.endIndex) - this.#source.lineAt(node.startIndex) + 1 >= minLines;
    }

    #label(...nodes: readonly (Node | undefined)[]): string {
        return this.#clipped(nodes, CONDITION_LENGTH);
    }

    #clipped(nodes: readonly (Node | undefined)[], maxLength: number, fallback?: string): string {
        return compactLabel(this.#codeText(...nodes), maxLength, fallback);
    }

    #codeText(...nodes: readonly (Node | undefined)[]): string {
        return codeText(this.#source, ...nodes.filter((node) => node !== undefined));
    }
}

/** The function called by `call`, which may be parenthesized. */
export function calleeOf(call: Node): Node | undefined {
    return withoutParentheses(fieldOf(call, 'function'));
}

/** The items of a `with` statement. Parentheses around all of them are not part of any item. */
export function withItemsOf(statement: Node): WithItem[] {
    const items = childOfType(statement, 'with_clause')?.namedChildren.filter((child) => child.type === 'with_item') ?? [];
    const values = items.map((item) => fieldOf(item, 'value')).filter((value) => value !== undefined);
    const [single] = values;
    // The grammar takes the parentheses around a single item, with or without a trailing comma, for a part of its expression
    const nodes = values.length === 1 && single !== undefined ? parenthesizedItems(single) : values;
    return nodes.map((node) => ({ node, ...splitAsPattern(node) }));
}

function parenthesizedItems(value: Node): Node[] {
    const contents = value.namedChildren.filter(isCode);
    const isList = value.type === 'tuple' || (value.type === 'parenthesized_expression' && !contents.some((node) => NEEDS_PARENTHESES.has(node.type)));
    return isList && contents.length > 0 ? contents : [value];
}

/** Splits `expression as target`. The grammar makes `c as target` the alternative of `a if b else c as target`. */
function splitAsPattern(node: Node): Pick<WithItem, 'expression' | 'target'> {
    let pattern: Node | undefined = node;
    while (pattern?.type === 'conditional_expression' || pattern?.type === 'lambda') {
        pattern = pattern.namedChildren.findLast(isCode);
    }
    return pattern?.type === 'as_pattern'
        ? { expression: pattern.namedChildren.find(isCode), target: fieldOf(pattern, 'alias') }
        : { expression: node, target: undefined };
}

function describeElse(node: Node): PythonBlockSpec | undefined {
    switch (node.parent?.type) {
        case 'for_statement':
        case 'while_statement':
            return controlFlow(node, 'else (no break)');
        case 'try_statement':
            return controlFlow(node, 'else (no exception)');
        default:
            return undefined;
    }
}

function controlFlow(node: Node, label: string): PythonBlockSpec {
    return suite(node, 'CONTROL_FLOW', label);
}

function suite(node: Node, kind: SemanticBlockKind, label: string, details: readonly string[] = []): PythonBlockSpec {
    return { kind, label, range: { start: node.startIndex, end: codeEndOf(node) }, details, ownsSuite: true };
}

/** Describes an expression together with the parentheses it is wrapped in to span several lines. */
function expression(node: Node, kind: SemanticBlockKind, label: string): PythonBlockSpec {
    let outermost = node;
    while (outermost.parent?.type === 'parenthesized_expression' || outermost.parent?.type === 'await') {
        outermost = outermost.parent;
    }
    return { kind, label, range: { start: outermost.startIndex, end: outermost.endIndex }, details: [], ownsSuite: false };
}

/** Conditions are parenthesized to wrap them over several lines; a tuple needs its parentheses. */
function unwrapped(condition: Node | undefined): Node | undefined {
    const inner = withoutParentheses(condition);
    return inner === undefined || inner.type === 'tuple' ? condition : inner;
}

function isParenthesized(node: Node): boolean {
    return node.type === 'parenthesized_expression' || node.type === 'tuple';
}

/** Whether a call, attribute access, or subscription of `node` continues the chain. */
function isReceiver(node: Node): boolean {
    const parent = node.parent;
    switch (parent?.type) {
        case 'decorator':
        case 'attribute':
        case 'call': // Its arguments have a node of their own in between
            return true;
        case 'subscript':
            return fieldOf(parent, 'value')?.equals(node) ?? false;
        default:
            return false;
    }
}

/** The children after the first one of a type in `after`, or all if that is empty, up to one of a type in `before`. */
function childrenBetween(node: Node, after: readonly string[], before: readonly string[]): Node[] {
    const { children } = node;
    const start = after.length === 0 ? 0 : children.findIndex((child) => after.includes(child.type)) + 1;
    const length = children.slice(start).findIndex((child) => before.includes(child.type));
    return children.slice(start, length < 0 ? undefined : start + length);
}
