import type { SemanticBlock, SemanticBlockKind } from '../../core/blocks/models.ts';
import type { ExtractedAnnotation } from '../../core/lang/annotationBadges.ts';
import { NO_COMMENTS } from '../../core/lang/blockDocComments.ts';
import { compactLabel } from '../../core/lang/blockFactory.ts';
import type { OffsetRange } from '../../core/lang/languageSupport.ts';
import type { ParsedSource } from '../../core/source.ts';
import { trim } from '../../core/text.ts';
import { childInField, firstChild, type SyntaxNode, type SyntaxTree } from '../nodes.ts';
import { BlockCollector } from './blockCollector.ts';
import { commentsAbove, isFallThroughRemark, javadoc } from './comments.ts';
import { isInnerLink, methodChainOf, MIN_CHAIN_LINES, MIN_CHAINED_CALLS } from './methodChain.ts';
import { annotationName, annotationsOf, isInitializer, isTry, javaTree, modifiersOf } from './syntax.ts';

const MAX_EXPRESSION_LENGTH = 40;

/** Type declarations, mapped to the keyword introducing them. */
const TYPE_KEYWORDS: ReadonlyMap<string, string> = new Map([
    ['class_declaration', 'class'],
    ['interface_declaration', 'interface'],
    ['enum_declaration', 'enum'],
    ['record_declaration', 'record'],
    ['annotation_type_declaration', '@interface'],
]);

/**
 * Extracts the multi-line blocks of a Java file: types and their members, initializers, control flow (`if` chains, `switch`
 * with its rules and `case` groups, loops, labeled statements), `try` with its `catch`/`finally` clauses, `synchronized`
 * blocks, lambdas, anonymous classes, and fluent call chains.
 */
export function extractJavaBlocks(source: ParsedSource): SemanticBlock[] {
    return new JavaBlockExtractor(source).extract();
}

/** What a statement's card shows, independent of where the statement is located. */
interface StatementCard {
    readonly kind: SemanticBlockKind;
    readonly summary: string;
    readonly details?: readonly string[];
}

/** Statements of a `switch` below one or more labels. */
interface CaseGroup {
    readonly labels: readonly SyntaxNode[];
    /** End of the last statement. */
    readonly end: number;
}

class JavaBlockExtractor {
    readonly #source: ParsedSource;
    readonly #tree: SyntaxTree;
    readonly #collector: BlockCollector;
    /** Groups that have not been visited yet, by the node with their first label. */
    readonly #caseGroups = new Map<SyntaxNode, CaseGroup>();

    constructor(source: ParsedSource) {
        this.#source = source;
        this.#tree = javaTree(source);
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
        const typeKeyword = TYPE_KEYWORDS.get(node.type);
        if (typeKeyword !== undefined) {
            this.#addDeclaration(node, 'TYPE', (name) => `${typeKeyword} ${name}`);
            return;
        }
        switch (node.type) {
            case 'method_declaration':
            case 'constructor_declaration':
            case 'compact_constructor_declaration':
                this.#addDeclaration(node, 'FUNCTION', (name) => `${name}(...)`, this.#lockDetails(node));
                break;
            case 'enum_constant':
                this.#addDeclaration(node, 'TYPE', (name) => name);
                break;
            case 'static_initializer':
                this.#add(node, { kind: 'IMPL', summary: 'static initializer' }, firstChild(node, 'block'));
                break;
            case 'block':
                if (isInitializer(node)) {
                    this.#add(node, { kind: 'IMPL', summary: 'instance initializer' }, node);
                }
                break;
            case 'lambda_expression': {
                const body = childInField(node, 'body');
                if (body?.type === 'block') {
                    this.#add(node, { kind: 'CLOSURE', summary: `${this.#label(childInField(node, 'parameters'))} -> { ... }` }, body);
                }
                break;
            }
            case 'object_creation_expression': {
                const body = firstChild(node, 'class_body');
                if (body !== undefined) {
                    this.#add(node, { kind: 'CLOSURE', summary: `new ${this.#label(childInField(node, 'type'))}() { ... }` }, body);
                }
                break;
            }
            case 'method_invocation':
                this.#addChain(node);
                break;
            case 'switch_block':
                this.#findCaseGroups(node);
                break;
            case 'switch_block_statement_group': {
                const caseGroup = this.#caseGroups.get(node);
                if (caseGroup !== undefined) {
                    this.#addCaseGroup(caseGroup, node.start);
                }
                break;
            }
            case 'catch_clause': {
                const parameter = this.#label(firstChild(node, 'catch_formal_parameter'));
                this.#add(node, { kind: 'ERROR', summary: `catch (${parameter})` }, childInField(node, 'body'));
                break;
            }
            default:
                this.#addStatement(node);
                if (isTry(node)) {
                    this.#addFinally(node);
                }
        }
    }

    #addDeclaration(
        node: SyntaxNode,
        kind: SemanticBlockKind,
        summarize: (name: string) => string,
        details: readonly string[] = [],
    ): void {
        const body = childInField(node, 'body');
        const nameNode = childInField(node, 'name');
        const name = nameNode === undefined ? '' : this.#tree.textOf(nameNode);
        const lines = this.#collector.linesOf(node.start, node.end);
        if (body === undefined || name === '' || lines.end <= lines.start) {
            return;
        }
        const above = this.#collector.takeCommentAbove(lines.start);
        const doc = this.#docCommentOf(node);
        const prose = doc === undefined ? NO_COMMENTS : javadoc(this.#tree.textOf(doc), this.#source.lineAt(doc.start));
        const hasProse = prose.firstCommentLine !== undefined;
        const annotations = annotationsOf(node);
        const fallbackSummary = summarize(name);
        this.#collector.add(
            {
                startLine: lines.start,
                endLine: lines.end,
                kind,
                fallbackSummary,
                // A second Javadoc would detach an existing one that only holds block tags such as `@param`
                template: doc === undefined || hasProse ? 'BLOCK_DOC_LINE' : 'LINE_COMMENT',
                header: this.#tree.codeBetween(node.start, body.start, annotations) || fallbackSummary,
                symbolName: name,
                annotations: this.#badgesOf(annotations),
                details,
            },
            hasProse ? prose : (above ?? NO_COMMENTS),
        );
    }

    /** The Javadoc comment belonging to `declaration`, from which other comments may separate it. */
    #docCommentOf(declaration: SyntaxNode): OffsetRange | undefined {
        const comments = this.#tree.commentsBefore(declaration.start);
        const nearest = comments.findIndex((comment) => /^(?:\/\*\*(?!\/)|\/\/\/)/.test(this.#tree.textOf(comment)));
        const last = comments[nearest];
        if (last === undefined || this.#tree.textOf(last).startsWith('/*')) {
            return last;
        }
        // Every line of a Markdown comment is a comment of its own to the grammar
        let { start } = last;
        for (const comment of comments.slice(nearest + 1)) {
            const isInLineAbove = this.#source.lineAt(comment.end) === this.#source.lineAt(start) - 1;
            if (!isInLineAbove || !this.#tree.textOf(comment).startsWith('///')) {
                break;
            }
            start = comment.start;
        }
        return { start, end: last.end };
    }

    #badgesOf(annotations: readonly SyntaxNode[]): ExtractedAnnotation[] {
        const badges = new Map<string, ExtractedAnnotation>();
        for (const annotation of annotations) {
            const name = annotationName(this.#tree, annotation);
            const full = this.#tree.codeOf(annotation);
            if (name !== undefined && !badges.has(full)) {
                badges.set(full, { compact: `@${name}`, full });
            }
        }
        return [...badges.values()];
    }

    /** The lock held by a synchronized method. */
    #lockDetails(method: SyntaxNode): string[] {
        const keywords = modifiersOf(method).map((modifier) => modifier.type);
        if (!keywords.includes('synchronized')) {
            return [];
        }
        if (!keywords.includes('static')) {
            return ['Synchronized on: this'];
        }
        let owner = method.parent;
        while (owner !== undefined && (owner.type.endsWith('_body') || owner.type === 'enum_body_declarations')) {
            owner = owner.parent;
        }
        const name = TYPE_KEYWORDS.has(owner?.type ?? '') ? childInField(owner, 'name') : undefined;
        return name === undefined ? [] : [`Synchronized on: ${this.#tree.textOf(name)}.class`];
    }

    #addChain(call: SyntaxNode): void {
        if (isInnerLink(call)) {
            return;
        }
        const { start, end } = this.#collector.linesOf(call.start, call.end);
        if (end - start + 1 < MIN_CHAIN_LINES) {
            return;
        }
        const chain = methodChainOf(this.#tree, call);
        if (chain.callCount >= MIN_CHAINED_CALLS) {
            this.#add(call, { kind: chain.kind, summary: chain.label });
        }
    }

    #addStatement(statement: SyntaxNode): void {
        const body = bodyOf(statement);
        // `else if` is part of the enclosing statement's card, and so is a branch without a place for a description
        const isElse = statement.field === 'alternative' && statement.parent?.type === 'if_statement';
        const isPartOfIf = isElse && (statement.type === 'if_statement' || body === undefined);
        if (statement.parent?.type === 'labeled_statement' || isPartOfIf) {
            return;
        }
        const card = this.#describe(statement);
        if (card !== undefined) {
            this.#add(statement, card, body);
        }
    }

    #describe(statement: SyntaxNode): StatementCard | undefined {
        switch (statement.type) {
            case 'if_statement':
                return { kind: 'CONTROL_FLOW', summary: `if (${this.#condition(statement)})` };
            case 'switch_expression':
                return { kind: 'CONTROL_FLOW', summary: `switch (${this.#condition(statement)})` };
            case 'switch_rule':
                return { kind: 'CONTROL_FLOW', summary: `${this.#caseLabel([statement])} -> ...` };
            case 'for_statement':
                return { kind: 'LOOP', summary: `for (${this.#label(childInField(statement, 'condition'), ';;')})` };
            case 'enhanced_for_statement': {
                const [name, value] = [childInField(statement, 'name'), childInField(statement, 'value')];
                return { kind: 'LOOP', summary: `for (${this.#label(name)} : ${this.#label(value)})` };
            }
            case 'while_statement':
                return { kind: 'LOOP', summary: `while (${this.#condition(statement)})` };
            case 'do_statement':
                return { kind: 'LOOP', summary: `do ... while (${this.#condition(statement)})` };
            case 'synchronized_statement':
                return { kind: 'RESOURCE', summary: `synchronized (${this.#condition(statement)})` };
            case 'try_statement':
            case 'try_with_resources_statement':
                return this.#describeTry(statement);
            case 'labeled_statement':
                return this.#describeLabeled(statement);
            default:
                return undefined;
        }
    }

    #describeLabeled(statement: SyntaxNode): StatementCard | undefined {
        // Labels may be nested; `name: { ... }` is a plain block
        const names: string[] = [];
        let target: SyntaxNode | undefined = statement;
        while (target?.type === 'labeled_statement') {
            names.push(`${this.#label(target.children[0])}: `);
            target = target.children.at(-1);
        }
        const card: StatementCard | undefined =
            target?.type === 'block' ? { kind: 'CONTROL_FLOW', summary: '{ ... }' } : target && this.#describe(target);
        return card && { ...card, summary: names.join('') + card.summary };
    }

    #describeTry(statement: SyntaxNode): StatementCard {
        const resources = (childInField(statement, 'resources')?.children ?? [])
            .filter((child) => child.type === 'resource')
            .map((resource) => {
                const name = childInField(resource, 'name');
                return name === undefined ? this.#label(resource) : this.#tree.textOf(name);
            });
        const catches = statement.children.filter((child) => child.type === 'catch_clause');
        const caughtTypes = catches
            .flatMap((clause) => {
                const type = firstChild(firstChild(clause, 'catch_formal_parameter'), 'catch_type');
                return type === undefined ? [] : this.#tree.codeOf(type).split('|');
            })
            .map(trim)
            .filter((type) => type !== '');
        const clauses = [
            'try',
            ...(catches.length > 0 ? ['catch'] : []),
            ...(firstChild(statement, 'finally_clause') === undefined ? [] : ['finally']),
        ];
        return {
            kind: resources.length === 0 ? 'ERROR' : 'RESOURCE',
            summary: resources.length === 0 ? clauses.join(' / ') : 'try-with-resources',
            details: [
                ...(resources.length > 0 ? [`Manages: ${resources.join(', ')}`] : []),
                ...(caughtTypes.length > 0 ? [`Catches: ${[...new Set(caughtTypes)].join(' | ')}`] : []),
            ],
        };
    }

    #addFinally(statement: SyntaxNode): void {
        const clause = firstChild(statement, 'finally_clause');
        const body = firstChild(clause, 'block');
        if (clause !== undefined && body !== undefined) {
            this.#add(clause, { kind: 'ERROR', summary: 'finally' }, body);
        }
    }

    /** Finds the old-style `case A: case B: statements` groups of a `switch`, each of which gets a block at its first label. */
    #findCaseGroups(switchBlock: SyntaxNode): void {
        // The grammar starts another group at every label
        let labels: SyntaxNode[] = [];
        for (const group of switchBlock.children) {
            if (group.type !== 'switch_block_statement_group') {
                continue;
            }
            labels.push(group);
            const last = group.children.at(-1);
            const hasStatements = last !== undefined && last.type !== ':' && last.type !== 'switch_label';
            if (hasStatements) {
                this.#caseGroups.set(labels[0] ?? group, { labels, end: last.end });
                labels = [];
            }
        }
    }

    #addCaseGroup({ labels, end: endOffset }: CaseGroup, startOffset: number): void {
        const { start, end } = this.#collector.linesOf(startOffset, endOffset);
        if (end <= start) {
            return;
        }
        const comments = this.#collector.takeCommentAbove(start) ?? NO_COMMENTS;
        this.#collector.add(
            {
                startLine: start,
                endLine: end,
                kind: 'CONTROL_FLOW',
                fallbackSummary: `${this.#caseLabel(labels)}: ...`,
                template: 'LINE_COMMENT',
            },
            isFallThroughRemark(comments) ? NO_COMMENTS : comments,
        );
    }

    /** Joins the labels of `cases`, which are rules or groups of a `switch`. */
    #caseLabel(cases: readonly SyntaxNode[]): string {
        const values = cases
            .flatMap((switchCase) => switchCase.children.filter((child) => child.type === 'switch_label'))
            .map((label) => {
                const keyword = label.children[0];
                return keyword?.type === 'case' ? this.#tree.codeBetween(keyword.end, label.end) : 'default';
            });
        const joined = compactLabel(values.join(', '), MAX_EXPRESSION_LENGTH);
        return values[0] === 'default' ? joined : `case ${joined}`;
    }

    /** Adds a block for code that is no declaration. */
    #add(node: SyntaxNode, card: StatementCard, body?: SyntaxNode): void {
        const { start: startLine, end: endLine } = this.#collector.linesOf(node.start, node.end);
        const { kind, summary: fallbackSummary, details = [] } = card;
        this.#collector.addCode({ startLine, endLine, kind, fallbackSummary, details }, body?.start);
    }

    /** Text within the parentheses behind the keyword of `statement`. */
    #condition(statement: SyntaxNode): string {
        const [open, ...rest] = firstChild(statement, 'parenthesized_expression')?.children ?? [];
        const close = rest.at(-1);
        return compactLabel(open && close && this.#tree.codeBetween(open.end, close.start), MAX_EXPRESSION_LENGTH);
    }

    #label(node: SyntaxNode | undefined, fallback?: string): string {
        return compactLabel(node && this.#tree.codeOf(node), MAX_EXPRESSION_LENGTH, fallback);
    }
}

/**
 * The braces behind the head of `statement`, which hold its description if it does not start its line. In a `switch`, a
 * comment there describes the first case.
 */
function bodyOf(statement: SyntaxNode): SyntaxNode | undefined {
    switch (statement.type) {
        case 'if_statement': {
            const branch = childInField(statement, 'consequence');
            return branch?.type === 'block' ? branch : undefined;
        }
        case 'labeled_statement': {
            const target = statement.children.at(-1);
            return target?.type === 'block' ? target : target && bodyOf(target);
        }
        default:
            return firstChild(statement, 'block');
    }
}
