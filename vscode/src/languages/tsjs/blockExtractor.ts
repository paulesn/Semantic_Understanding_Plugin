import type { SemanticBlock, SemanticBlockKind } from '../../core/blocks/models.ts';
import type { ExtractedAnnotation } from '../../core/lang/annotationBadges.ts';
import type { OffsetRange } from '../../core/lang/languageSupport.ts';
import type { ParsedSource } from '../../core/source.ts';
import { ellipsized } from '../../core/text.ts';
import { childIndexOf, childInField, firstChild, type SyntaxNode, type SyntaxTree } from '../nodes.ts';
import { BlockCollector, type TsJsBlock } from './blockCollector.ts';
import { describeCall, describeJsxLoop, MIN_LITERAL_LINES } from './callDescriber.ts';
import { MAX_LABEL_LENGTH } from './callLabels.ts';
import { bodyBracketOffset, functionShapeOf } from './functionShape.ts';
import {
    calleeOf,
    codeText,
    decoratorsBefore,
    type Extent,
    extentOf,
    isCall,
    isFunction,
    isFunctionExpression,
    isJsx,
    nameText,
    referenceName,
    syntaxTreeOf,
    unwrapped,
    withoutQuotes,
} from './syntax.ts';
import { bindingOf, DEFAULT_EXPORT, functionBindingOf } from './valueBinding.ts';

const MAX_EXPRESSION_LENGTH = 40;
const MAX_CLOSURE_LENGTH = 40;
const MAX_DECORATOR_LENGTH = 200;
const MAX_HEADER_LENGTH = 300;

const LOGICAL_OPERATORS: ReadonlySet<string> = new Set(['&&', '||', '??']);

/**
 * Extracts the multi-line blocks of a TypeScript or JavaScript file: functions, classes and types, React hooks and JSX
 * conditions and lists, tests, promise chains, array pipelines, large literals, and control flow.
 */
export function extractTsJsBlocks(source: ParsedSource): SemanticBlock[] {
    return new BlockVisitor(source, syntaxTreeOf(source)).run();
}

/** Properties of a type declaration that cannot be read off its node. */
interface TypeName {
    /** Declaration or statement whose lines are covered. */
    readonly owner: SyntaxNode;
    readonly symbolName: string | undefined;
    readonly label?: string;
}

/** A function or type that is shown with its declaration text. */
interface Declaration {
    readonly label: string;
    readonly symbolName: string;
    /** Offset where the body, or the operator in front of it, begins. */
    readonly headerEnd: number;
    /** Offset of the bracket opening the body, if there is one. */
    readonly bodyStart: number | undefined;
}

/** Turns the nodes of one file, visited in pre-order (outer constructs first), into blocks. */
class BlockVisitor {
    readonly #tree: SyntaxTree;
    readonly #collector: BlockCollector;
    /** Functions represented by the block of an enclosing construct, such as the callback of a hook. */
    readonly #absorbedFunctions = new Set<SyntaxNode>();

    constructor(source: ParsedSource, tree: SyntaxTree) {
        this.#tree = tree;
        this.#collector = new BlockCollector(source, tree);
    }

    run(): SemanticBlock[] {
        const stack = this.#tree.nodes.slice(0, 1);
        for (let node = stack.pop(); node !== undefined; node = stack.pop()) {
            this.#visit(node);
            // Decorators in front of a declaration are part of it and thus come after it
            const isWrapper = node.type === 'class_body' || node.type === 'export_statement';
            pushReversed(stack, isWrapper ? node.children.filter((child) => child.type !== 'decorator') : node.children);
            pushReversed(stack, outerDecoratorsOf(node));
        }
        return this.#collector.result();
    }

    #visit(node: SyntaxNode): void {
        if (!node.isNamed) {
            return;
        }
        if (isFunctionExpression(node)) {
            this.#addFunctionExpression(node);
        } else if (isFunction(node)) {
            this.#addFunction(node, node, undefined);
        } else if (isCall(node)) {
            this.#addCall(node);
        }
        switch (node.type) {
            case 'jsx_expression':
                this.#addJsxExpression(node);
                break;
            case 'class_static_block':
                this.#collector.add(extentOf(node), {
                    kind: 'IMPL',
                    label: 'static { ... }',
                    bodyStart: childInField(node, 'body')?.start,
                });
                break;
            case 'internal_module':
            case 'module':
                this.#addModule(node);
                break;
            case 'ambient_declaration':
                this.#addGlobalAugmentation(node, firstChild(node, 'global'), firstChild(node, 'statement_block'));
                break;
            case 'expression_statement':
                this.#addNestedGlobalAugmentation(node);
                break;
            case 'type_alias_declaration':
                this.#addType(node, 'type', firstChild(node, '='));
                break;
            case 'interface_declaration':
                this.#addType(node, 'interface', childInField(node, 'body'));
                break;
            case 'enum_declaration':
                this.#addType(node, 'enum', childInField(node, 'body'));
                break;
            case 'class_declaration':
            case 'abstract_class_declaration':
                this.#addType(node, 'class', childInField(node, 'body'));
                break;
            case 'class':
                this.#addClassExpression(node);
                break;
            case 'object':
                this.#addLiteral(node, '{…}');
                break;
            case 'array':
                this.#addLiteral(node, '[…]');
                break;
            case 'switch_case':
            case 'switch_default':
                this.#addCase(node);
                break;
            case 'try_statement':
                this.#addTry(node);
                break;
            default:
                this.#addStatement(node);
        }
    }

    // region Functions and types

    #addFunctionExpression(node: SyntaxNode): void {
        if (this.#absorbedFunctions.has(node)) {
            return;
        }
        const binding = functionBindingOf(this.#tree, node);
        if (binding === undefined) {
            this.#addClosure(node);
        } else {
            this.#addFunction(node, binding.owner, binding.symbolName);
        }
    }

    /**
     * @param owner Declaration whose lines are covered, e.g. the `const` statement an arrow function is assigned to.
     * @param bindingName Name the function is assigned to; `DEFAULT_EXPORT` if it only is the default export.
     */
    #addFunction(node: SyntaxNode, owner: SyntaxNode, bindingName: string | undefined): void {
        const shape = functionShapeOf(node);
        const nameNode = childInField(node, 'name');
        const ownName = nameNode && nameText(this.#tree, nameNode);
        const isDefaultName = bindingName === DEFAULT_EXPORT && ownName !== undefined;
        const name = isDefaultName ? ownName : (bindingName ?? ownName);
        if (shape === undefined || name === undefined) {
            return;
        }
        this.#absorb(shape.curried);

        const isNamedDeclaration = firstChild(node, 'function') !== undefined && name === ownName;
        let label = `${name}(...)`;
        if (isNamedDeclaration) {
            label = `function${firstChild(node, '*') === undefined ? '' : '*'} ${name}(...)`;
        } else if (firstChild(node, 'get') !== undefined) {
            label = `get ${name}()`;
        } else if (firstChild(node, 'set') !== undefined) {
            label = `set ${name}(...)`;
        }
        this.#addDeclaration('FUNCTION', extentWithDecoratorsOf(node, owner), {
            label,
            symbolName: name,
            headerEnd: shape.signatureEnd,
            bodyStart: bodyBracketOffset(this.#tree, node),
        });
    }

    #addClosure(node: SyntaxNode): void {
        const shape = functionShapeOf(node);
        if (shape === undefined) {
            return;
        }
        this.#absorb(shape.curried);
        // `(r) =>\n    r.json()` is a one-liner that did not fit
        if (!shape.hasBlockBody && !this.#collector.spansLines(shape.body, 2)) {
            return;
        }
        const signature = codeText(this.#tree, { start: node.start, end: shape.signatureEnd }, MAX_CLOSURE_LENGTH);
        const label = `${signature}${shape.isArrow ? ' =>' : ''}${shape.hasBlockBody ? ' { ... }' : ' ...'}`;
        this.#collector.add(extentOf(node), { kind: 'CLOSURE', label, bodyStart: bodyBracketOffset(this.#tree, node) });
    }

    #absorb(functions: readonly SyntaxNode[]): void {
        for (const node of functions) {
            this.#absorbedFunctions.add(node);
        }
    }

    #addClassExpression(node: SyntaxNode): void {
        const body = childInField(node, 'body');
        const keyword = firstChild(node, 'class');
        if (body === undefined || keyword === undefined) {
            return;
        }
        const binding = bindingOf(this.#tree, node);
        if (binding?.symbolName === undefined) {
            const head = codeText(this.#tree, { start: keyword.start, end: body.start }, MAX_CLOSURE_LENGTH);
            this.#collector.add(extentOf(node), { kind: 'CLOSURE', label: `${head} { ... }`, bodyStart: body.start });
            return;
        }
        const ownName = this.#nameOf(node);
        const isDefaultName = binding.symbolName === DEFAULT_EXPORT && ownName !== undefined;
        this.#addType(node, 'class', body, { owner: binding.owner, symbolName: isDefaultName ? ownName : binding.symbolName });
    }

    #addModule(node: SyntaxNode): void {
        const name = childInField(node, 'name');
        const [keyword] = node.children;
        if (name !== undefined && keyword !== undefined) {
            const symbolName = withoutQuotes(this.#tree.codeOf(name));
            this.#addType(node, this.#tree.textOf(keyword), childInField(node, 'body'), { owner: node, symbolName });
        }
    }

    /** `declare global { ... }` */
    #addGlobalAugmentation(declaration: SyntaxNode, keyword: SyntaxNode | undefined, body: SyntaxNode | undefined): void {
        if (keyword !== undefined && body !== undefined) {
            const extent = { ...extentOf(declaration), end: body.end };
            const names = { label: 'declare global', symbolName: 'global' };
            this.#addDeclaration('TYPE', extent, { ...names, headerEnd: body.start, bodyStart: body.start });
        }
    }

    /** `global { ... }` in a module declaration, which the parser takes for an expression followed by a block. */
    #addNestedGlobalAugmentation(statement: SyntaxNode): void {
        if (statement.parent?.parent?.type === 'module' && this.#tree.textOf(statement) === 'global') {
            const next = statement.parent.children[childIndexOf(statement) + 1];
            this.#addGlobalAugmentation(statement, statement, next?.type === 'statement_block' ? next : undefined);
        }
    }

    /** @param body Where the declaration's header ends. */
    #addType(
        node: SyntaxNode,
        keyword: string,
        body: SyntaxNode | undefined,
        { owner, symbolName, label = `${keyword} ${symbolName}` }: TypeName = { owner: node, symbolName: this.#nameOf(node) },
    ): void {
        if (body !== undefined && symbolName !== undefined) {
            const extent = extentWithDecoratorsOf(node, owner);
            this.#addDeclaration('TYPE', extent, { label, symbolName, headerEnd: body.start, bodyStart: body.start });
        }
    }

    #addDeclaration(kind: SemanticBlockKind, extent: Extent, { label, symbolName, headerEnd, bodyStart }: Declaration): void {
        const { start, decorators } = extent;
        this.#collector.add(extent, {
            kind,
            label,
            // Decorators of parameters are part of the signature, unlike those of the declaration itself
            header: codeText(this.#tree, { start, end: headerEnd }, MAX_HEADER_LENGTH, decorators) || label,
            symbolName,
            annotations: this.#badgesOf(decorators),
            bodyStart,
        });
    }

    #badgesOf(decorators: readonly SyntaxNode[]): ExtractedAnnotation[] {
        const badges = new Map<string, ExtractedAnnotation>();
        for (const decorator of decorators) {
            const [, expression] = decorator.children;
            const target = expression && unwrapped(expression);
            const name = referenceName(this.#tree, isCall(target) ? calleeOf(target) : target);
            const full = codeText(this.#tree, decorator, MAX_DECORATOR_LENGTH);
            if (name !== undefined && !badges.has(full)) {
                badges.set(full, { compact: `@${name}`, full });
            }
        }
        return [...badges.values()];
    }

    #nameOf(node: SyntaxNode): string | undefined {
        const name = childInField(node, 'name');
        return name && (this.#tree.textOf(name) || undefined);
    }

    // endregion

    // region Calls, literals, and JSX

    #addCall(call: SyntaxNode): void {
        if (!this.#collector.spansLines(call, 2)) {
            return;
        }
        const found = describeCall(this.#tree, call);
        if (found === undefined || !this.#collector.spansLines(call, found.minLines)) {
            return;
        }
        if (found.callback !== undefined) {
            this.#absorbedFunctions.add(found.callback);
        }
        this.#collector.add(extentOf(found.owner), found.block);
    }

    /** `const routes = { ... }`, `module.exports = { ... }`, `export default [ ... ]`, ... */
    #addLiteral(literal: SyntaxNode, abbreviation: string): void {
        if (!this.#collector.spansLines(literal, MIN_LITERAL_LINES)) {
            return;
        }
        const binding = bindingOf(this.#tree, literal);
        // Nested objects are details of the outer one, and a bare literal has no name to show
        if (binding === undefined || binding.prefix === '' || binding.owner.type === 'pair') {
            return;
        }
        const label = binding.prefix + abbreviation;
        this.#collector.add(extentOf(binding.owner), { kind: 'DSL', label, bodyStart: literal.start });
    }

    /** `{condition && <Panel/>}`, `{condition ? <A/> : <B/>}`, and `{items.map(item => <li/>)}` between JSX tags. */
    #addJsxExpression(container: SyntaxNode): void {
        const content = container.parent?.type === 'jsx_element' ? container.children.find((child) => child.isNamed) : undefined;
        if (content === undefined) {
            return;
        }
        const expression = unwrapped(content);
        if (expression.type === 'ternary_expression' || isLogicalExpression(this.#tree, expression)) {
            const label = `{${ellipsized(this.#renderJsx(expression), MAX_LABEL_LENGTH)}}`;
            this.#collector.add(extentOf(container), { kind: 'CONTROL_FLOW', label });
            return;
        }
        const loop = describeJsxLoop(this.#tree, expression);
        if (loop !== undefined && this.#collector.spansLines(container, 2)) {
            this.#absorbedFunctions.add(loop.callback);
            const bodyStart = bodyBracketOffset(this.#tree, loop.callback);
            this.#collector.add(extentOf(container), { kind: 'LOOP', label: `{${loop.label}}`, bodyStart });
        }
    }

    /** Renders conditions and alternatives like the source, but only the names of the elements they show. */
    #renderJsx(expression: SyntaxNode): string {
        let rendered = '';
        // What is left to render, last part first: text as it is, or an operand
        const parts: (string | SyntaxNode | undefined)[] = [expression];
        while (parts.length > 0 && rendered.length <= MAX_LABEL_LENGTH) {
            const part = parts.pop();
            if (typeof part === 'string') {
                rendered += part;
                continue;
            }
            const value = part && unwrapped(part);
            if (value === undefined) {
                rendered += '...';
            } else if (isJsx(value)) {
                const tag = firstChild(value, 'jsx_opening_element') ?? value;
                const name = childInField(tag, 'name');
                rendered += `<${name === undefined ? '' : this.#tree.textOf(name)}>`;
            } else if (value.type === 'ternary_expression') {
                rendered += `${this.#labelOf(childInField(value, 'condition'))} ? `;
                parts.push(childInField(value, 'alternative'), ' : ', childInField(value, 'consequence'));
            } else if (isLogicalExpression(this.#tree, value)) {
                const operator = childInField(value, 'operator');
                parts.push(childInField(value, 'right'), ` ${operator && this.#tree.textOf(operator)} `, childInField(value, 'left'));
            } else {
                rendered += describeJsxLoop(this.#tree, value)?.label ?? this.#labelOf(value);
            }
        }
        return rendered;
    }

    // endregion

    // region Statements

    #addStatement(node: SyntaxNode): void {
        // Labels are part of the statement they precede, and an "else if" is part of the outermost "if"
        const isElseIf = node.type === 'if_statement' && node.parent?.type === 'else_clause';
        const block = isElseIf || node.parent?.type === 'labeled_statement' ? undefined : this.#describeStatement(node);
        if (block !== undefined) {
            this.#collector.add(extentOf(node), block);
        }
    }

    #describeStatement(node: SyntaxNode): TsJsBlock | undefined {
        switch (node.type) {
            case 'if_statement':
                return {
                    kind: 'CONTROL_FLOW',
                    label: `if (${this.#conditionOf(node, 'condition')})`,
                    bodyStart: blockStart(childInField(node, 'consequence')),
                };
            case 'switch_statement':
                return {
                    kind: 'CONTROL_FLOW',
                    label: `switch (${this.#conditionOf(node, 'value')})`,
                    bodyStart: childInField(node, 'body')?.start,
                };
            case 'for_in_statement':
                return loop(node, `for${firstChild(node, 'await') === undefined ? '' : ' await'} (${this.#loopHead(node)})`);
            case 'for_statement':
                return loop(node, `for (${this.#loopHead(node)})`);
            case 'while_statement':
                return loop(node, `while (${this.#conditionOf(node, 'condition')})`);
            case 'do_statement':
                return loop(node, `do ... while (${this.#conditionOf(node, 'condition')})`);
            case 'labeled_statement':
                return this.#describeLabeled(node);
            default:
                return undefined;
        }
    }

    #describeLabeled(node: SyntaxNode): TsJsBlock | undefined {
        let labels = '';
        let target: SyntaxNode | undefined = node;
        while (target?.type === 'labeled_statement') {
            labels += `${this.#labelOf(childInField(target, 'label'))}: `;
            target = childInField(target, 'body');
        }
        if (target?.type === 'statement_block') {
            return { kind: 'CONTROL_FLOW', label: `${labels}{ ... }`, bodyStart: target.start };
        }
        const block = target && this.#describeStatement(target);
        return block && { ...block, label: labels + block.label };
    }

    /** `const x of xs` for `for (const x of xs) { ... }`. */
    #loopHead(node: SyntaxNode): string {
        const range = parenthesesIn(node);
        return range === undefined ? '...' : codeText(this.#tree, range, MAX_EXPRESSION_LENGTH);
    }

    /** Source of the condition in the field `name`, without the parentheses around it. */
    #conditionOf(node: SyntaxNode, name: string): string {
        return this.#labelOf(parenthesesIn(childInField(node, name)));
    }

    #labelOf(range: OffsetRange | undefined): string {
        return (range && codeText(this.#tree, range, MAX_EXPRESSION_LENGTH)) || '...';
    }

    /** Adds one block per `case A: case B: statements` group, starting at its first label. */
    #addCase(clause: SyntaxNode): void {
        const siblings = clause.parent?.children ?? [];
        const index = childIndexOf(clause);
        const previous = siblings[index - 1];
        if (previous !== undefined && isCase(previous) && firstStatementIn(previous) === undefined) {
            return;
        }
        const values: string[] = [];
        for (let position = index; ; position++) {
            const member = siblings[position];
            if (member === undefined || !isCase(member)) {
                return;
            }
            values.push(member.type === 'switch_default' ? 'default' : this.#labelOf(childInField(member, 'value')));
            const statement = firstStatementIn(member);
            if (statement !== undefined) {
                const label = ellipsized(values.join(', '), MAX_EXPRESSION_LENGTH);
                this.#collector.add(
                    { ...extentOf(clause), end: member.end },
                    {
                        kind: 'CONTROL_FLOW',
                        label: values[0] === 'default' ? `${label}: ...` : `case ${label}: ...`,
                        bodyStart: blockStart(statement),
                    },
                );
                return;
            }
        }
    }

    #addTry(node: SyntaxNode): void {
        const handler = childInField(node, 'handler');
        const finalizer = childInField(node, 'finalizer');
        const details = handler === undefined ? [] : this.#caughtTypes(handler);
        this.#collector.add(extentOf(node), {
            kind: 'ERROR',
            label: ['try', ...(handler === undefined ? [] : ['catch']), ...(finalizer === undefined ? [] : ['finally'])].join(' / '),
            details,
            bodyStart: childInField(node, 'body')?.start,
        });
        if (handler !== undefined) {
            const range = parenthesesIn(handler);
            const parameter = range === undefined ? '' : ` (${codeText(this.#tree, range, MAX_EXPRESSION_LENGTH)})`;
            const bodyStart = childInField(handler, 'body')?.start;
            this.#collector.add(extentOf(handler), { kind: 'ERROR', label: `catch${parameter}`, details, bodyStart });
        }
        if (finalizer !== undefined) {
            const bodyStart = childInField(finalizer, 'body')?.start;
            this.#collector.add(extentOf(finalizer), { kind: 'ERROR', label: 'finally', bodyStart });
        }
    }

    /** JavaScript catches everything; what a clause handles shows in its `error instanceof X` checks. */
    #caughtTypes(handler: SyntaxNode): string[] {
        const parameter = childInField(handler, 'parameter');
        const body = childInField(handler, 'body');
        if (parameter?.type !== 'identifier' || body === undefined) {
            return [];
        }
        const variable = this.#tree.textOf(parameter);
        const types = new Set<string>();
        const stack = [body];
        for (let node = stack.pop(); node !== undefined; node = stack.pop()) {
            const left = childInField(node, 'left');
            if (node.type === 'binary_expression' && left !== undefined && firstChild(node, 'instanceof') !== undefined) {
                if (this.#tree.textOf(left) === variable) {
                    types.add(this.#labelOf(childInField(node, 'right')));
                }
            }
            if (node.type !== 'catch_clause') {
                pushReversed(stack, node.children);
            }
        }
        return types.size === 0 ? [] : [`Catches: ${[...types].join(' | ')}`];
    }

    // endregion
}

/** Adds `nodes` to `stack` so that the first one is taken off first. */
function pushReversed(stack: SyntaxNode[], nodes: readonly SyntaxNode[]): void {
    for (let index = nodes.length - 1; index >= 0; index--) {
        const node = nodes[index];
        if (node !== undefined) {
            stack.push(node);
        }
    }
}

/** Extent of `owner`, the declaration or statement around `node`, including decorators of `node` itself. */
function extentWithDecoratorsOf(node: SyntaxNode, owner: SyntaxNode): Extent {
    const extent = extentOf(owner);
    return owner === node ? extent : { ...extent, decorators: [...extent.decorators, ...extentOf(node).decorators] };
}

/** Decorators of the declaration `node` that the syntax tree places in front of it. */
function outerDecoratorsOf(node: SyntaxNode): SyntaxNode[] {
    if (node.type === 'decorator') {
        return [];
    }
    if (node.parent?.type === 'class_body') {
        return decoratorsBefore(node);
    }
    const isExported = node.parent?.type === 'export_statement' && (node.field === 'declaration' || node.field === 'value');
    return isExported ? (node.parent?.children ?? []).filter((child) => child.type === 'decorator') : [];
}

function isLogicalExpression(tree: SyntaxTree, node: SyntaxNode): boolean {
    const operator = node.type === 'binary_expression' ? childInField(node, 'operator') : undefined;
    return operator !== undefined && LOGICAL_OPERATORS.has(tree.textOf(operator));
}

function loop(node: SyntaxNode, label: string): TsJsBlock {
    return { kind: 'LOOP', label, bodyStart: blockStart(childInField(node, 'body')) };
}

function blockStart(statement: SyntaxNode | undefined): number | undefined {
    return statement?.type === 'statement_block' ? statement.start : undefined;
}

/** What is between the parentheses directly in `node`. */
function parenthesesIn(node: SyntaxNode | undefined): OffsetRange | undefined {
    const open = firstChild(node, '(');
    const close = firstChild(node, ')');
    return open && close && { start: open.end, end: close.start };
}

function isCase(node: SyntaxNode): boolean {
    return node.type === 'switch_case' || node.type === 'switch_default';
}

function firstStatementIn(clause: SyntaxNode): SyntaxNode | undefined {
    return childInField(clause, 'body');
}
