import type { Node } from 'web-tree-sitter';
import type { CommentTemplate, SemanticBlockKind } from '../../core/blocks/models.ts';
import { compactLabel } from '../../core/lang/blockFactory.ts';
import type { ParsedSource } from '../../core/source.ts';
import { substringBefore, trim } from '../../core/text.ts';
import { childOfType, fieldOf } from '../nodes.ts';

const CONDITION_LENGTH = 40;
const GUARD_LENGTH = 24;
const LOOP_PATTERN_LENGTH = 24;
const LOOP_SOURCE_LENGTH = 32;
const CLOSURE_HEAD_LENGTH = 36;
const TYPE_LENGTH = 40;
const CHAIN_BASE_LENGTH = 24;
const CHAIN_LENGTH = 60;

const MIN_CHAIN_LINES = 3;
const MIN_CHAIN_CALLS = 2;

/** Calls that tell an iterator/stream pipeline from other fluent APIs such as builders. */
const PIPELINE_CALLS: ReadonlySet<string> = new Set([
    'iter', 'iter_mut', 'into_iter', 'par_iter', 'par_iter_mut', 'into_par_iter', 'drain',
    'chars', 'bytes', 'lines', 'keys', 'values',
    'map', 'filter', 'filter_map', 'flat_map', 'flatten', 'fold', 'try_fold', 'scan', 'zip', 'enumerate',
    'for_each', 'try_for_each', 'collect',
]);

/** Expressions that consist of a block and thus make a closure worth folding. */
const BLOCK_EXPRESSIONS: ReadonlySet<string> = new Set([
    'block', 'unsafe_block', 'async_block', 'gen_block', 'const_block', 'try_block',
]);

/** Nodes whose first child is a receiver, i.e. an earlier part of the same chain. */
const CHAIN_LINKS: ReadonlySet<string> = new Set(['field_expression', 'await_expression', 'try_expression']);

/** Types of all nodes that `describe` can turn into a block. */
export const BLOCK_TYPES: ReadonlySet<string> = new Set([
    'function_item', 'struct_item', 'union_item', 'enum_item', 'trait_item', 'impl_item', 'type_item', 'mod_item',
    'foreign_mod_item', 'macro_definition',
    'match_expression', 'match_arm', 'if_expression', 'let_declaration', 'unsafe_block', 'async_block',
    'loop_expression', 'while_expression', 'for_expression', 'closure_expression',
    'call_expression', 'field_expression', 'await_expression', 'try_expression',
]);

/** What a Rust construct contributes to its block, before position, comments, and attributes are attached. */
export interface RustBlockSpec {
    readonly kind: SemanticBlockKind;
    /** Summary shown while the block has no description of its own. */
    readonly label: string;
    readonly template: CommentTemplate;
    /** Offset at which the signature of a declaration ends. */
    readonly bodyStart?: number;
    readonly symbolName?: string;
    /**
     * Offset of the bracket opening the body of an expression. A block that cannot be described from above is described on
     * the line after it.
     */
    readonly bodyOpening?: number;
    /** Lines the code itself must span, not counting leading docs and attributes. */
    readonly minCodeLines: number;
}

/** Whether `node` is an item, which owns the doc comments above it. */
export function isItem(node: Node): boolean {
    return node.type.endsWith('_item') || node.type === 'macro_definition';
}

/** Offset of the pattern of a match arm. The grammar fails to parse the name in `name @ (a | b)`, which precedes the arm then. */
export function patternStartOf(arm: Node, source: ParsedSource): number {
    const previous = arm.previousSibling;
    const isName = previous?.type === 'ERROR' && /^\w+\s*@$/.test(source.text.slice(previous.startIndex, previous.endIndex));
    return (isName ? previous : (fieldOf(arm, 'pattern') ?? arm)).startIndex;
}

/** Decides which Rust syntax nodes are semantic blocks, and how they are categorized and labelled. */
export class RustBlockDescriber {
    readonly #source: ParsedSource;

    constructor(source: ParsedSource) {
        this.#source = source;
    }

    /** Describes `node`, whose parent is a `parentType`, or returns `undefined` when it is not a block. */
    describe(node: Node, parentType: string | undefined): RustBlockSpec | undefined {
        switch (node.type) {
            case 'function_item':
                return this.#declaration(node, 'FUNCTION', `fn ${this.#nameOf(node)}(...)`, fieldOf(node, 'body'));
            case 'struct_item':
                return this.#type(node, 'struct', fieldOf(node, 'body'));
            case 'union_item':
                return this.#type(node, 'union', fieldOf(node, 'body'));
            case 'enum_item':
                return this.#type(node, 'enum', fieldOf(node, 'body'));
            case 'trait_item':
                return this.#type(node, 'trait', fieldOf(node, 'body'));
            case 'type_item':
                return this.#type(node, 'type', childOfType(node, '='));
            case 'mod_item':
                return this.#type(node, 'mod', fieldOf(node, 'body'));
            case 'macro_definition':
                return this.#type(node, 'macro_rules!', childOfType(node, '{', '(', '['));
            case 'foreign_mod_item':
                return this.#externBlock(node);
            case 'impl_item':
                return this.#impl(node);
            case 'match_expression':
                return controlFlow(`match ${this.#label(fieldOf(node, 'value'), CONDITION_LENGTH)}`, fieldOf(node, 'body'));
            case 'match_arm':
                return this.#matchArm(node);
            case 'if_expression':
                // The outermost `if` block covers its whole `else if` chain
                return parentType === 'else_clause'
                    ? undefined
                    : controlFlow(`if ${this.#label(fieldOf(node, 'condition'), CONDITION_LENGTH)}`, fieldOf(node, 'consequence'));
            case 'let_declaration':
                return this.#letElse(node);
            case 'loop_expression':
                return this.#loop(node, 'loop');
            case 'while_expression':
                return this.#loop(node, `while ${this.#label(fieldOf(node, 'condition'), CONDITION_LENGTH)}`);
            case 'for_expression': {
                const pattern = this.#label(fieldOf(node, 'pattern'), LOOP_PATTERN_LENGTH, '_');
                return this.#loop(node, `for ${pattern} in ${this.#label(fieldOf(node, 'value'), LOOP_SOURCE_LENGTH)}`);
            }
            case 'closure_expression':
                return this.#closure(node);
            case 'async_block':
                return expression('ASYNC', childOfType(node, 'move') === undefined ? 'async' : 'async move', childOfType(node, 'block'));
            case 'unsafe_block':
                return controlFlow('unsafe', childOfType(node, 'block'));
            case 'call_expression':
            case 'field_expression':
            case 'await_expression':
            case 'try_expression':
                return isPartOfChain(node, parentType) ? undefined : this.#pipeline(node);
            default:
                return undefined;
        }
    }

    #type(node: Node, keyword: string, body: Node | undefined): RustBlockSpec | undefined {
        return this.#declaration(node, 'TYPE', `${keyword} ${this.#nameOf(node)}`, body);
    }

    #declaration(node: Node, kind: SemanticBlockKind, label: string, body: Node | undefined): RustBlockSpec | undefined {
        if (body === undefined) {
            return undefined;
        }
        const name = fieldOf(node, 'name');
        return {
            kind,
            label,
            template: 'DOC_COMMENT',
            bodyStart: body.startIndex,
            ...(name !== undefined && { symbolName: this.#textOf(name) }),
            minCodeLines: 2,
        };
    }

    #externBlock(node: Node): RustBlockSpec | undefined {
        const label = this.#label(childOfType(node, 'extern_modifier'), TYPE_LENGTH);
        const spec = this.#declaration(node, 'TYPE', label, fieldOf(node, 'body'));
        // rustc warns about `///` on extern blocks, so descriptions are written as plain comments
        return spec && { ...spec, template: 'LINE_COMMENT' };
    }

    #impl(node: Node): RustBlockSpec | undefined {
        const type = fieldOf(node, 'type');
        const trait = fieldOf(node, 'trait');
        const traitPrefix = trait === undefined ? '' : `${this.#label(trait, TYPE_LENGTH)} for `;
        const label = `impl ${traitPrefix}${this.#label(type, TYPE_LENGTH, '<type>')}`;
        const spec = this.#declaration(node, 'IMPL', label, fieldOf(node, 'body'));
        return spec && { ...spec, ...(type !== undefined && { symbolName: trim(substringBefore(this.#textOf(type), '<')) }) };
    }

    #matchArm(node: Node): RustBlockSpec | undefined {
        const pattern = fieldOf(node, 'pattern');
        if (pattern === undefined) {
            return undefined;
        }
        const guard = childOfType(pattern, 'if');
        const label = compactLabel(this.#slice(patternStartOf(node, this.#source), guard?.startIndex ?? pattern.endIndex), CONDITION_LENGTH);
        if (guard === undefined) {
            return controlFlow(`${label} => ...`);
        }
        return controlFlow(`${label} ${compactLabel(this.#slice(guard.startIndex, pattern.endIndex), GUARD_LENGTH)} => ...`);
    }

    #letElse(node: Node): RustBlockSpec | undefined {
        const pattern = fieldOf(node, 'pattern');
        const branch = fieldOf(node, 'alternative');
        const keyword = childOfType(node, 'else');
        if (pattern === undefined || branch === undefined || keyword === undefined) {
            return undefined;
        }
        if (!this.#slice(keyword.startIndex, branch.endIndex).includes('\n')) {
            return undefined;
        }
        const binding = this.#slice(pattern.startIndex, keyword.startIndex);
        return controlFlow(`let ${compactLabel(binding, CONDITION_LENGTH)} else`, branch);
    }

    #loop(node: Node, head: string): RustBlockSpec {
        const colon = childOfType(node, 'label') && childOfType(node, ':');
        const label = colon === undefined ? '' : `${this.#slice(node.startIndex, colon.endIndex)} `;
        return expression('LOOP', label + head, fieldOf(node, 'body'));
    }

    #closure(node: Node): RustBlockSpec | undefined {
        const body = fieldOf(node, 'body');
        if (body === undefined || !BLOCK_EXPRESSIONS.has(body.type)) {
            return undefined;
        }
        const opening = openingBraceOf(body);
        const isAsync = childOfType(node, 'async') !== undefined || body.type === 'async_block';
        const head = compactLabel(this.#slice(node.startIndex, opening), CLOSURE_HEAD_LENGTH);
        return { ...expression(isAsync ? 'ASYNC' : 'CLOSURE', `${head} { ... }`), bodyOpening: opening };
    }

    /**
     * Describes a chain such as `items.iter().filter(..).map(..).collect()?`, given its outermost link. The remaining links
     * are its receivers.
     */
    #pipeline(outermost: Node): RustBlockSpec | undefined {
        const links: string[] = [];
        const calls: string[] = [];
        let receiver: Node | undefined = outermost;
        while (receiver !== undefined) {
            const method = methodOf(receiver);
            if (method !== undefined) {
                const name = this.#textOf(fieldOf(method, 'field'));
                calls.push(name);
                links.push(`.${name}()`);
                receiver = fieldOf(method, 'value');
            } else if (receiver.type === 'field_expression') {
                links.push(`.${this.#textOf(fieldOf(receiver, 'field'))}`);
                receiver = fieldOf(receiver, 'value');
            } else if (receiver.type === 'await_expression') {
                links.push('.await');
                receiver = receiver.firstNamedChild ?? undefined;
            } else if (receiver.type === 'try_expression') {
                links.push('?');
                receiver = receiver.firstNamedChild ?? undefined;
            } else {
                break;
            }
        }
        if (calls.length < MIN_CHAIN_CALLS || !calls.some((name) => PIPELINE_CALLS.has(name))) {
            return undefined;
        }
        const label = compactLabel(this.#chainBase(receiver) + links.reverse().join(''), CHAIN_LENGTH);
        return { ...expression('TRANSFORM', label), minCodeLines: MIN_CHAIN_LINES };
    }

    #chainBase(receiver: Node | undefined): string {
        const callee = receiver?.type === 'call_expression' ? fieldOf(receiver, 'function') : undefined;
        // Macros look like calls here, see `withMacroArguments`
        return callee === undefined || this.#textOf(callee).endsWith('!')
            ? this.#label(receiver, CHAIN_BASE_LENGTH)
            : `${this.#label(callee, CHAIN_BASE_LENGTH)}()`;
    }

    #nameOf(node: Node): string {
        return this.#textOf(fieldOf(node, 'name')) || '<anonymous>';
    }

    #label(node: Node | undefined, maxLength: number, fallback?: string): string {
        return compactLabel(this.#textOf(node), maxLength, fallback);
    }

    #textOf(node: Node | undefined): string {
        return node === undefined ? '' : this.#slice(node.startIndex, node.endIndex);
    }

    #slice(start: number, end: number): string {
        return this.#source.text.slice(start, end);
    }
}

function expression(kind: SemanticBlockKind, label: string, body?: Node): RustBlockSpec {
    return { kind, label, template: 'LINE_COMMENT', minCodeLines: 2, ...(body !== undefined && { bodyOpening: openingBraceOf(body) }) };
}

function controlFlow(label: string, body?: Node): RustBlockSpec {
    return expression('CONTROL_FLOW', label, body);
}

/** Offset of the brace opening a block expression, i.e. behind its label and keywords. */
function openingBraceOf(body: Node): number {
    const block = body.type === 'block' ? body : (childOfType(body, 'block') ?? body);
    return (childOfType(block, '{') ?? block).startIndex;
}

/** The field expression `receiver.name` of a method call. */
function methodOf(node: Node): Node | undefined {
    if (node.type !== 'call_expression') {
        return undefined;
    }
    const callee = fieldOf(node, 'function');
    const method = callee?.type === 'generic_function' ? fieldOf(callee, 'function') : callee;
    // Tuple fields can be called only when parenthesized
    return method?.type === 'field_expression' && fieldOf(method, 'field')?.type === 'field_identifier' ? method : undefined;
}

/** Whether a method call, field access, `.await`, or `?` applies to `node`, or `node` merely names the called method. */
function isPartOfChain(node: Node, parentType = ''): boolean {
    return CHAIN_LINKS.has(parentType) || (node.type === 'field_expression' && ['call_expression', 'generic_function'].includes(parentType));
}
