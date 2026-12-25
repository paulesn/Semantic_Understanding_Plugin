import type { CommentTemplate, SemanticBlock, SemanticBlockKind } from '../../core/blocks/models.ts';
import type { ExtractedAnnotation } from '../../core/lang/annotationBadges.ts';
import { NO_COMMENTS } from '../../core/lang/blockDocComments.ts';
import { compactLabel } from '../../core/lang/blockFactory.ts';
import type { ExtractionContext, OffsetRange } from '../../core/lang/languageSupport.ts';
import type { ParsedSource } from '../../core/source.ts';
import { isBlank, trim } from '../../core/text.ts';
import { BlockCollector } from '../java/blockCollector.ts';
import { childInField, firstChild, type SyntaxNode } from '../nodes.ts';
import { type Card, CallCards, clipLabel } from './callCards.ts';
import { commentsAbove, kdocProse } from './comments.ts';
import { headerOf } from './headers.ts';
import { kdocFacts } from './kdocTags.ts';
import {
    type Call,
    callOf,
    hasMultiLineLambda,
    type KotlinTree,
    lambdaOwner,
    modifiersOf,
    operatorOf,
    trailingLambdaOf,
    unquote,
} from './syntax.ts';
import { kotlinTree } from './tree.ts';

const MAX_CONDITION_LENGTH = 40;
const MAX_LOOP_VARIABLE_LENGTH = 24;
const MAX_LOOP_RANGE_LENGTH = 32;
const MAX_CAUGHT_TYPES_LENGTH = 80;
const MAX_SIGNATURE_LENGTH = 60;
const MAX_LAMBDA_PARAMETERS_LENGTH = 32;
const MAX_LAMBDA_TARGET_LENGTH = 40;

/** Containers of properties that are not local. */
const MEMBER_CONTAINERS: ReadonlySet<string> = new Set(['source_file', 'class_body', 'enum_class_body']);

/**
 * Extracts the multi-line blocks of a Kotlin file or script: declarations (functions, constructors, types, `init`, lazy
 * delegates, property accessors), control flow, `try`/`catch`/`finally`, loops, object literals, lambdas, and calls with a
 * multi-line trailing lambda.
 */
export function extractKotlinBlocks(source: ParsedSource, context?: ExtractionContext): SemanticBlock[] {
    return new KotlinBlockExtractor(source, context?.fileName.endsWith('.kts') ?? false).extract();
}

interface Declaration {
    readonly kind: SemanticBlockKind;
    readonly fallbackSummary: string;
    readonly header: string;
    readonly symbolName: string | undefined;
    readonly template?: CommentTemplate;
    readonly extraBadges?: readonly ExtractedAnnotation[];
    readonly extraDetails?: readonly string[];
    /** Start of a child expression that never gets a card of its own because this block represents it. */
    readonly absorbedStart?: number | undefined;
    /** End of the code to cover if it is not the end of the declaration. */
    readonly end?: number;
}

class KotlinBlockExtractor {
    readonly #source: ParsedSource;
    readonly #tree: KotlinTree;
    readonly #cards: CallCards;
    readonly #collector: BlockCollector;
    /** Lines covered by a block, of which only the outermost one is kept. */
    readonly #coveredSpans = new Set<string>();
    /** Calls found by means of a node that includes their receiver, waiting for the node of their callee. */
    readonly #calls = new Map<SyntaxNode, Call>();

    constructor(source: ParsedSource, isScript: boolean) {
        this.#source = source;
        this.#tree = kotlinTree(source);
        this.#cards = new CallCards(source, this.#tree, isScript);
        this.#collector = new BlockCollector(source, commentsAbove);
    }

    extract(): SemanticBlock[] {
        for (const node of this.#tree.nodes) {
            if (node.isNamed) {
                this.#visit(node);
            }
        }
        return this.#collector.result();
    }

    #visit(node: SyntaxNode): void {
        switch (node.type) {
            case 'function_declaration':
                this.#addFunction(node);
                break;
            case 'anonymous_function': {
                const body = firstChild(node, 'function_body');
                if (body !== undefined) {
                    const signature = clipLabel(headerOf(this.#tree, node, body.start), MAX_SIGNATURE_LENGTH);
                    const label = `${signature} ${firstChild(body, 'block') === undefined ? '= ...' : '{ ... }'}`;
                    this.#addExpression(node, { kind: 'CLOSURE', label }, firstChild(body, 'block'));
                }
                break;
            }
            case 'secondary_constructor': {
                const body = firstChild(node, 'block');
                if (body !== undefined) {
                    this.#addDeclaration(node, {
                        kind: 'FUNCTION',
                        fallbackSummary: 'constructor(...)',
                        header: headerOf(this.#tree, node, body.start),
                        symbolName: 'constructor',
                    });
                }
                break;
            }
            case 'anonymous_initializer':
                this.#addDeclaration(node, {
                    kind: 'IMPL',
                    fallbackSummary: 'init',
                    header: 'init',
                    symbolName: 'init',
                    template: 'LINE_COMMENT',
                });
                break;
            case 'class_declaration':
                this.#addClass(node);
                break;
            case 'enum_entry':
                this.#addEnumEntry(node);
                break;
            case 'object_declaration':
            case 'companion_object':
                this.#addObject(node);
                break;
            case 'object_literal': {
                const body = firstChild(node, 'class_body');
                const signature = clipLabel(headerOf(this.#tree, node, body?.start ?? node.end), MAX_SIGNATURE_LENGTH);
                this.#addExpression(node, { kind: 'CLOSURE', label: `${signature} { ... }` }, body);
                break;
            }
            case 'type_alias': {
                const symbolName = this.#nameOf(firstChild(node, 'identifier'));
                this.#addDeclaration(node, {
                    kind: 'TYPE',
                    fallbackSummary: `typealias ${symbolName ?? '<alias>'}`,
                    header: headerOf(this.#tree, node, node.end),
                    symbolName,
                });
                break;
            }
            case 'property_declaration':
                this.#addProperty(node);
                break;
            case 'if_expression':
                this.#addIf(node);
                break;
            case 'when_expression': {
                const subject = this.#parenthesized(firstChild(node, 'when_subject'));
                const label = subject === undefined ? 'when' : `when (${compactLabel(subject, MAX_CONDITION_LENGTH)})`;
                this.#addExpression(node, { kind: 'CONTROL_FLOW', label });
                break;
            }
            case 'when_entry':
                this.#addWhenEntry(node);
                break;
            case 'try_expression':
                this.#addTry(node);
                break;
            case 'catch_block': {
                const [open, close] = [firstChild(node, '('), firstChild(node, ')')];
                const parameter = compactLabel(open && close && this.#tree.text.slice(open.end, close.start), MAX_CONDITION_LENGTH);
                this.#addExpression(node, { kind: 'ERROR', label: `catch (${parameter})` }, firstChild(node, 'block'));
                break;
            }
            case 'finally_block':
                this.#addExpression(node, { kind: 'ERROR', label: 'finally' }, firstChild(node, 'block'));
                break;
            case 'for_statement':
            case 'while_statement':
            case 'do_while_statement':
                this.#addLoop(node);
                break;
            case 'binary_expression':
                this.#addCard(node, this.#cards.ofElvis(node));
                break;
            case 'call_expression':
            case 'navigation_expression': {
                const call = callOf(this.#tree, node);
                if (call !== undefined && call.callee !== node) {
                    this.#calls.set(call.callee, call);
                }
                const isPartOfCall = call === undefined && node.parent?.type === 'call_expression' && node.parent.children[0] === node;
                if (!isPartOfCall && (call === undefined ? node.type === 'navigation_expression' : call.receiver !== undefined)) {
                    this.#addCard(node, this.#cards.ofChain(node));
                }
                break;
            }
            case 'lambda_literal':
                if (lambdaOwner(this.#tree, node) === undefined) {
                    this.#addExpression(node, { kind: 'CLOSURE', label: this.#lambdaLabel(node) }, openingOf(node));
                }
                break;
        }
        const call = this.#calls.get(node);
        if (hasMultiLineLambda(this.#tree, call)) {
            this.#addCode(call.callee.start, call.node.end, this.#cards.ofCall(call), openingOf(trailingLambdaOf(call))?.start);
        }
    }

    #addFunction(node: SyntaxNode): void {
        const body = firstChild(node, 'function_body');
        const name = this.#nameOf(childInField(node, 'name'));
        if (body === undefined || name === undefined) {
            return;
        }
        // `suspend fun load() = withContext(Dispatchers.IO) { ... }` is one card, so it inherits the call's facts
        const bodyCard = this.#expressionBodyCard(body);
        this.#addDeclaration(node, {
            kind: 'FUNCTION',
            fallbackSummary: `fun ${name}(...)`,
            header: headerOf(this.#tree, node, body.start),
            symbolName: name,
            extraBadges: bodyCard?.badges ?? [],
            extraDetails: bodyCard?.details ?? [],
            absorbedStart: this.#absorbedStart(body),
        });
    }

    #addClass(node: SyntaxNode): void {
        const name = this.#nameOf(childInField(node, 'name'));
        const keyword = this.#classKeyword(node);
        this.#addDeclaration(node, {
            kind: 'TYPE',
            fallbackSummary: `${keyword} ${name ?? '<class>'}`,
            header: headerOf(this.#tree, node, firstChild(node, 'class_body', 'enum_class_body')?.start ?? node.end),
            symbolName: name,
        });
    }

    #classKeyword(node: SyntaxNode): string {
        const modifiers = modifiersOf(this.#tree, node);
        if (firstChild(node, 'interface') !== undefined) {
            if (firstChild(node, 'fun') !== undefined) {
                return 'fun interface';
            }
            return modifiers.has('sealed') ? 'sealed interface' : 'interface';
        }
        // The first match wins, e.g. for `inline value class`
        const kind = ['enum', 'annotation', 'data', 'value', 'inline', 'sealed'].find((modifier) => modifiers.has(modifier));
        return kind === undefined ? 'class' : `${kind === 'inline' ? 'value' : kind} class`;
    }

    #addEnumEntry(node: SyntaxNode): void {
        const body = firstChild(node, 'class_body');
        if (body === undefined) {
            return;
        }
        const name = this.#nameOf(firstChild(node, 'identifier'));
        this.#addDeclaration(node, {
            kind: 'TYPE',
            fallbackSummary: `${name ?? '<entry>'} { ... }`,
            header: headerOf(this.#tree, node, body.start),
            symbolName: name,
            end: body.end,
        });
    }

    #addObject(node: SyntaxNode): void {
        const isCompanion = node.type === 'companion_object';
        const nameNode = childInField(node, 'name');
        const name = nameNode && (this.#tree.textOf(nameNode) || undefined);
                const modifier = isCompanion ? 'companion ' : modifiersOf(this.#tree, node).has('data') ? 'data ' : '';
        const keyword = `${modifier}object`;
        this.#addDeclaration(node, {
            kind: isCompanion ? 'IMPL' : 'TYPE',
            fallbackSummary: name === undefined ? keyword : `${keyword} ${name}`,
            header: headerOf(this.#tree, node, firstChild(node, 'class_body')?.start ?? node.end),
            symbolName: name ?? (isCompanion ? 'companion' : undefined),
        });
    }

    /**
     * A property computed by a multi-line delegate lambda (`by lazy { ... }`) or by its only accessor is one block. With both
     * a getter and a setter, each multi-line accessor gets its own block below the declaration.
     */
    #addProperty(node: SyntaxNode): void {
        const name = this.#nameOf(firstChild(firstChild(node, 'variable_declaration'), 'identifier'));
        if (name === undefined) {
            return;
        }
        const template = MEMBER_CONTAINERS.has(node.parent?.type ?? '') ? 'BLOCK_DOC_LINE' : 'LINE_COMMENT';
        const delegate = firstChild(node, 'property_delegate');
        const delegateCall = callOf(this.#tree, delegate?.children.at(-1));
        if (hasMultiLineLambda(this.#tree, delegateCall)) {
            this.#addDeclaration(node, {
                kind: 'FUNCTION',
                fallbackSummary: `${name} by ${delegateCall.name} { ... }`,
                header: headerOf(this.#tree, node, delegateCall.lambdaArgument?.start ?? node.end),
                symbolName: name,
                template,
                absorbedStart: delegateCall.callee.start,
            });
            return;
        }

        const accessors = node.children.filter(
            (child) => (child.type === 'getter' || child.type === 'setter') && firstChild(child, 'function_body') !== undefined,
        );
        const firstAccessor = firstChild(node, 'getter', 'setter');
        const accessorsStart = firstAccessor && this.#tree.prefixOf(firstAccessor).start;
        const headEnd = (firstChild(node, '=') ?? delegate)?.start ?? accessorsStart ?? node.end;
        for (const accessor of accessors) {
            const body = firstChild(accessor, 'function_body');
            if (body === undefined || !this.#spansLines(accessor)) {
                continue;
            }
            const coversProperty = accessors.length === 1;
            const accessorHead = headerOf(this.#tree, accessor, body.start);
            const bodyCard = this.#expressionBodyCard(body);
            this.#addDeclaration(coversProperty ? node : accessor, {
                kind: 'FUNCTION',
                fallbackSummary: `${name} ${accessorHead}`,
                header: `${headerOf(this.#tree, node, headEnd)} ${accessorHead}`,
                symbolName: name,
                template: coversProperty ? template : 'LINE_COMMENT',
                extraBadges: [...this.#tree.annotationsOf(accessor), ...(bodyCard?.badges ?? [])],
                extraDetails: bodyCard?.details ?? [],
                absorbedStart: this.#absorbedStart(body),
            });
        }
    }

    /** Whether `accessor` covers several lines together with the comment above it. */
    #spansLines(accessor: SyntaxNode): boolean {
        const { start } = this.#tree.prefixOf(accessor);
        const [comment] = this.#tree.commentsBefore(start);
        const isAttached =
            comment !== undefined &&
            isBlank(this.#lineBefore(comment.start)) &&
            (this.#isKdoc(comment) || !/\n[^\n]*\n/.test(this.#tree.text.slice(comment.end, start)));
        const lines = this.#collector.linesOf(isAttached ? comment.start : start, accessor.end);
        return lines.end > lines.start;
    }

    #addIf(node: SyntaxNode): void {
        // An `else if` branch belongs to the outermost `if`, which already spans the whole chain
        const { parent } = node;
        const hasElse = parent?.type === 'if_expression' && firstChild(parent, 'else') !== undefined;
        const isElseIf = hasElse && parent.children.at(-1) === node;
        if (!isElseIf) {
            const thenBranch = node.children[node.children.findIndex((child) => child.type === ')') + 1];
            this.#addExpression(node, { kind: 'CONTROL_FLOW', label: `if (${this.#condition(node)})` }, this.#blockOf(thenBranch));
        }
    }

    #addWhenEntry(node: SyntaxNode): void {
        // Annotations and prefix operators in front of the condition have no nodes
        const lineStart = this.#source.offsetAt(this.#source.lineAt(node.start), 0);
        const operators = /[-!+ \t]*$/.exec(this.#tree.text.slice(lineStart, node.start))?.[0] ?? '';
        const start = Math.min(node.start - operators.length, this.#tree.prefixOf(node).start);
        const conditions = this.#tree.text.slice(start, firstChild(node, '->')?.start ?? node.end);
        // Without the semicolon that may separate it from the next entry
        const end = node.children.findLast((child) => child.type !== ';')?.end ?? node.end;
        this.#addCode(start, end, { kind: 'CONTROL_FLOW', label: `${compactLabel(conditions, MAX_CONDITION_LENGTH)} -> ...` });
    }

    #addLoop(node: SyntaxNode): void {
        const { children } = node;
        const keyword = children.find((child) => child.type === 'for' || child.type === 'while' || child.type === 'do');
        const body = node.type === 'do_while_statement' ? firstChild(node, 'block') : this.#blockOf(children.at(-1));
        let label: string;
        if (node.type === 'for_statement') {
            const [open, inKeyword, close] = [firstChild(node, '('), firstChild(node, 'in'), firstChild(node, ')')];
            const variable = open && inKeyword && this.#textBetween(open, inKeyword);
            const range = inKeyword && close && this.#textBetween(inKeyword, close);
            label = `for (${compactLabel(variable, MAX_LOOP_VARIABLE_LENGTH, '_')} in ${compactLabel(range, MAX_LOOP_RANGE_LENGTH)})`;
        } else {
            label = `${node.type === 'while_statement' ? 'while' : 'do ... while'} (${this.#condition(node)})`;
        }
        // A label such as `outer@` is not part of the loop
        this.#addCode(keyword?.start ?? node.start, node.end, { kind: 'LOOP', label }, body?.start);
    }

    #addTry(node: SyntaxNode): void {
        const catches = node.children.filter((child) => child.type === 'catch_block');
        const hasFinally = firstChild(node, 'finally_block') !== undefined;
        const label = catches.length === 0 ? 'try / finally' : hasFinally ? 'try / catch / finally' : 'try / catch';
        const caught = catches.flatMap((clause) => {
            const [colon, close] = [firstChild(clause, ':'), firstChild(clause, ')')];
            const type = colon && close && this.#textBetween(colon, close);
            return type === undefined || type === '' ? [] : [type];
        });
        const details = caught.length === 0 ? [] : [`Catches: ${compactLabel(caught.join(', '), MAX_CAUGHT_TYPES_LENGTH)}`];
        this.#addExpression(node, { kind: 'ERROR', label, details }, firstChild(node, 'block'));
    }

    #lambdaLabel(lambda: SyntaxNode): string {
        const parameters = (firstChild(lambda, 'lambda_parameters')?.children ?? [])
            .filter((child) => child.isNamed)
            .map((parameter) => this.#tree.textOf(parameter))
            .join(', ');
        const body = parameters === '' ? '{ ... }' : `{ ${clipLabel(parameters, MAX_LAMBDA_PARAMETERS_LENGTH)} -> ... }`;
        const target = this.#lambdaTarget(lambda);
        return target === undefined ? body : `${clipLabel(target, MAX_LAMBDA_TARGET_LENGTH)} = ${body}`;
    }

    /** Name of the argument, property, parameter, or variable that `lambda` is assigned to. */
    #lambdaTarget(lambda: SyntaxNode): string | undefined {
        const { parent } = lambda;
        const siblings = parent?.children ?? [];
        const equals = siblings[siblings.indexOf(lambda) - 1];
        if (parent === undefined || equals?.type !== '=') {
            return undefined;
        }
        switch (parent.type) {
            case 'assignment':
                return operatorOf(parent) === '=' && siblings[0] !== undefined ? this.#tree.textOf(siblings[0]) : undefined;
            case 'value_argument':
                return this.#nameOf(siblings[0]);
            case 'property_declaration':
                return this.#nameOf(firstChild(firstChild(parent, 'variable_declaration'), 'identifier'));
            case 'class_parameter':
                return this.#nameOf(firstChild(parent, 'identifier'));
            case 'function_value_parameters':
                // Default values are siblings of the parameters
                return this.#nameOf(firstChild(siblings[siblings.indexOf(equals) - 1], 'identifier'));
            default:
                return undefined;
        }
    }

    #expressionBodyCard(body: SyntaxNode): Card | undefined {
        const call = firstChild(body, 'block') === undefined ? callOf(this.#tree, body.children.at(-1)) : undefined;
        return hasMultiLineLambda(this.#tree, call) ? this.#cards.ofCall(call) : undefined;
    }

    /**
     * Start of an expression body that begins right behind the `=`. A separate card for it would begin in the middle of the
     * signature, so the declaration's card stands for both.
     */
    #absorbedStart(body: SyntaxNode): number | undefined {
        const expression = body.children[0]?.type === '=' ? body.children[1] : undefined;
        const isOnSameLine = expression !== undefined && this.#source.lineAt(expression.start) === this.#source.lineAt(body.start);
        return isOnSameLine ? expression.start : undefined;
    }

    /**
     * Adds a two-line card for `node`, described by its KDoc or the `//` comment above it. An annotated one-liner is not worth
     * folding: the code behind the annotations must span several lines.
     */
    #addDeclaration(node: SyntaxNode, declaration: Declaration): void {
        const { kind, fallbackSummary, header, symbolName, absorbedStart } = declaration;
        const { template = 'BLOCK_DOC_LINE', extraBadges = [], extraDetails = [] } = declaration;
        const prefix = this.#tree.prefixOf(node);
        const { start, end } = this.#collector.linesOf(prefix.start, declaration.end ?? node.end);
        if (!this.#cover(this.#source.lineAt(prefix.keywordStart), end)) {
            return;
        }
        this.#coveredSpans.add(`${start}-${end}`);
        if (absorbedStart !== undefined) {
            this.#coveredSpans.add(`${this.#source.lineAt(absorbedStart)}-${end}`);
        }

        const above = this.#collector.takeCommentAbove(start);
        const kdoc = this.#kdocOf(node);
        const prose = kdoc === undefined ? NO_COMMENTS : kdocProse(this.#tree.textOf(kdoc), this.#source.lineAt(kdoc.start));
        const hasProse = prose.firstCommentLine !== undefined;
        const badges = new Map([...this.#tree.annotationsOf(node), ...extraBadges].toReversed().map((badge) => [badge.full, badge]));
        this.#collector.add(
            {
                startLine: start,
                endLine: end,
                kind,
                fallbackSummary,
                // A second KDoc would detach an existing one that only holds tags such as `@param`
                template: kdoc === undefined || hasProse ? template : 'LINE_COMMENT',
                header,
                ...(symbolName !== undefined && { symbolName }),
                annotations: [...badges.values()].toReversed(),
                details: [...(kdoc === undefined ? [] : kdocFacts(this.#tree.textOf(kdoc))), ...extraDetails],
            },
            hasProse ? prose : (above ?? NO_COMMENTS),
        );
    }

    /** The KDoc comment of `declaration`, which usually precedes it but may also follow its annotations or its signature. */
    #kdocOf(declaration: SyntaxNode): OffsetRange | undefined {
        const { start } = this.#tree.prefixOf(declaration);
        const above = this.#tree.commentsBefore(start).find((comment) => this.#isKdoc(comment));
        if (above !== undefined) {
            return above;
        }
        // Comments within a body, a parameter list, or an accessor document something else
        const body = declaration.children.find((child) => /_body$|^block$/.test(child.type));
        const end = (body?.type === 'function_body' ? body.children.at(-1) : body)?.start ?? declaration.end;
        const parts = declaration.children.filter((child) => child !== body && child.type !== 'modifiers');
        const isNested = (comment: OffsetRange): boolean => parts.some((part) => comment.start >= part.start && comment.end <= part.end);
        const [accessor] = declaration.children.filter((child) => child.type === 'getter' || child.type === 'setter');
        const accessorComments = accessor === undefined ? [] : this.#tree.commentsBefore(this.#tree.prefixOf(accessor).start);
        return this.#tree
            .commentsWithin(start, end)
            .find((comment) => this.#isKdoc(comment) && !isNested(comment) && !accessorComments.includes(comment));
    }

    #isKdoc(comment: OffsetRange): boolean {
        return /^\/\*\*(?!\/)/.test(this.#tree.textOf(comment));
    }

    #addCard(node: SyntaxNode, card: Card | undefined): void {
        if (card !== undefined) {
            this.#addExpression(node, card);
        }
    }

    /** Adds a single-line card for a statement or expression. */
    #addExpression(node: SyntaxNode, card: Card, bodyOpening?: SyntaxNode): void {
        this.#addCode(node.start, node.end, card, bodyOpening?.start);
    }

    #addCode(start: number, end: number, card: Card, bodyOpening?: number): void {
        const lines = this.#collector.linesOf(start, end);
        if (this.#cover(lines.start, lines.end)) {
            const { kind, label, badges = [], details = [] } = card;
            this.#collector.addCode(
                { startLine: lines.start, endLine: lines.end, kind, fallbackSummary: label, annotations: badges, details },
                bodyOpening,
            );
        }
    }

    /** Claims the lines, returning `false` if there is only one or an enclosing block already has them. */
    #cover(startLine: number, endLine: number): boolean {
        const span = `${startLine}-${endLine}`;
        if (endLine <= startLine || this.#coveredSpans.has(span)) {
            return false;
        }
        this.#coveredSpans.add(span);
        return true;
    }

    #condition(node: SyntaxNode): string {
        return compactLabel(this.#parenthesized(node), MAX_CONDITION_LENGTH);
    }

    /** Source text within the first parentheses that are children of `node`. */
    #parenthesized(node: SyntaxNode | undefined): string | undefined {
        const [open, close] = [firstChild(node, '('), firstChild(node, ')')];
        return open && close && this.#textBetween(open, close);
    }

    /** Source text between two nodes without the comments and white space next to them. */
    #textBetween(before: SyntaxNode, after: SyntaxNode): string {
        const { text } = this.#tree;
        const comments = this.#tree.commentsWithin(before.end, after.start);
        let [start, end] = [before.end, after.start];
        for (const comment of comments) {
            start = isBlank(text.slice(start, comment.start)) ? comment.end : start;
        }
        for (const comment of comments.toReversed()) {
            end = comment.start >= start && isBlank(text.slice(comment.end, end)) ? comment.start : end;
        }
        return trim(text.slice(start, end));
    }

    /** Text of the line containing `offset` up to there. */
    #lineBefore(offset: number): string {
        return this.#source.line(this.#source.lineAt(offset)).slice(0, this.#source.columnAt(offset));
    }

    /** `node` if it is a block with braces of its own, rather than one made up for the grammar. */
    #blockOf(node: SyntaxNode | undefined): SyntaxNode | undefined {
        return node?.type === 'block' && this.#tree.text[node.start] === '{' ? node : undefined;
    }

    /** Name in an identifier without backticks. */
    #nameOf(identifier: SyntaxNode | undefined): string | undefined {
        return (identifier?.type === 'identifier' && unquote(this.#tree.textOf(identifier))) || undefined;
    }
}

/** The last token before the body of `lambda`: its arrow, or the brace if it declares no parameters. */
function openingOf(lambda: SyntaxNode | undefined): SyntaxNode | undefined {
    return firstChild(lambda, '->') ?? lambda?.children[0];
}
