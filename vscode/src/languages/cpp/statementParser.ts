import type { ExitPoint } from '../../core/exits/models.ts';
import { compactLabel } from '../../core/lang/blockFactory.ts';
import { ellipsized } from '../../core/text.ts';
import {
    type Declarator,
    DeclarationReader,
    EXPRESSION_KEYWORDS,
    type OperatorName,
    TYPE_PUNCTUATORS,
} from './declarationReader.ts';
import { ExitPointFinder } from './exitPointFinder.ts';
import type { CppConstruct, CppFunction, ScopeName } from './structure.ts';
import { isMacroName, NONE, STATEMENT_KEYWORDS } from './tokenReader.ts';
import type { TokenRange } from './tokens.ts';

/** Nesting beyond this is ignored; it only occurs in generated or malicious code. */
const MAX_DEPTH = 200;
/** Maximum length of conditions, loop heads, and the like in labels. */
export const CONDITION_LENGTH = 40;
const TEMPLATE_LENGTH = 160;

const LOOP_MACRO = /for_?(?:each|all|ever)|^for_/i;

/** Keywords that start a declaration and cannot follow a parameter list. */
const DECLARATION_KEYWORDS: ReadonlySet<string> = new Set([
    ...['auto', 'bool', 'char', 'class', 'constexpr', 'double', 'enum', 'explicit', 'extern', 'float', 'friend'],
    ...['inline', 'int', 'long', 'short', 'signed', 'static', 'struct', 'template', 'typedef', 'union', 'unsigned'],
    ...['using', 'virtual', 'void'],
]);

/** Keywords that follow a parameter list. */
const SIGNATURE_KEYWORDS: ReadonlySet<string> = new Set([
    ...['noexcept', 'const', 'volatile', 'override', 'final', 'requires', 'try', 'throw'],
]);
const SIGNATURE_PUNCTUATORS: ReadonlySet<string> = new Set(['::', '*', '&', '&&', '||', '!', '->', '...', '>', ':', ')']);
const PURE_SPECIFIERS: ReadonlySet<string> = new Set(['default', 'delete', '0']);
const NAMESPACE_TERMINATORS: ReadonlySet<string> = new Set(['{', '=', ';', '}']);
const TYPE_PREFIX_KEYWORDS: ReadonlySet<string> = new Set(['alignas', '__attribute__', '__declspec', '_Alignas']);
const LAMBDA_FOLLOWERS: ReadonlySet<string> = new Set([
    ...['(', '{', '<', '->', '[', 'mutable', 'constexpr', 'consteval', 'static', 'noexcept', 'requires', '__attribute__'],
]);

/** Collects what the parsers of a file's token fragments find; unordered. */
export interface ParseResult {
    readonly constructs: CppConstruct[];
    readonly functions: CppFunction[];
    readonly exits: ExitPoint[];
}

/** Syntactic surroundings of a statement. */
export interface Context {
    /** What kind of declarations or statements the innermost brace pair encloses. */
    readonly scope: 'NAMESPACE' | 'CLASS' | 'FUNCTION';
    /** Statement a `break` leaves, if known. */
    readonly breakTarget?: 'LOOP' | 'SWITCH' | undefined;
    readonly path: readonly ScopeName[];
}

const FILE_CONTEXT: Context = { scope: 'NAMESPACE', path: [] };

function nested(context: Context, scope: Context['scope'], names: readonly ScopeName[] = []): Context {
    return { scope, path: [...context.path, ...names] };
}

interface ScopeRange {
    readonly start: number;
    readonly end: number;
    readonly context: Context;
}

/** Everything in front of a declaration's own first token. */
interface Prefix {
    readonly start: number;
    /** Index of the declaration's own first token. */
    readonly next: number;
    /** Parameters and constraints of each `template` prefix. */
    readonly templates: readonly string[];
    readonly attributes: readonly TokenRange[];
}

/** A construct in terms of token indices; `last` is the index of its last token. */
interface Finding
    extends Pick<
        CppConstruct,
        'kind' | 'label' | 'isDeclaration' | 'header' | 'symbolName' | 'details' | 'isCaseGroup' | 'function'
    > {
    readonly first: number;
    readonly last: number;
    readonly attributes?: readonly TokenRange[];
    readonly body?: number;
}

/**
 * Tolerant recursive-descent parser for the statements and declarations in a sequence of tokens.
 *
 * It classifies code by its shape instead of resolving names, so macros, unknown types, and incomplete code are fine.
 * Positions are token indices; a method named after a construct takes the index of its first token and returns the index
 * after its last one. A `{` without a counterpart encloses the rest of the tokens, and constructs containing one are not
 * reported.
 */
export class StatementParser extends DeclarationReader {
    readonly #result: ParseResult;
    readonly #scopes: ScopeRange[] = [];
    readonly #exceptionSpecifications = new Set<number>();
    #depth = 0;

    /** @param result Receives everything found. */
    constructor(tokens: DeclarationReader['tokens'], result: ParseResult) {
        super(tokens);
        this.#result = result;
    }

    /** Parses the tokens as an excerpt found in `context`, or as a complete file without one. */
    parse(context: Context = FILE_CONTEXT): void {
        this.#statements(0, this.tokens.length, context);
        const surroundings = {
            contextAt: (offset: number) => this.contextAt(offset),
            exceptionSpecifications: this.#exceptionSpecifications,
        };
        new ExitPointFinder(this.tokens, this.match, surroundings, this.#result.exits).find();
    }

    /** Context of the innermost brace pair around `offset`. */
    contextAt(offset: number): Context {
        return this.#scopes.findLast(({ start, end }) => start <= offset && offset < end)?.context ?? FILE_CONTEXT;
    }

    /** Text of the condition between `open` and `close`, clipped for a label. */
    #condition(open: number, close: number): string {
        return compactLabel(this.source(open + 1, close), CONDITION_LENGTH);
    }

    /** Splits `[[nodiscard, deprecated("x")]]` groups into single attributes. */
    #attributeTexts(groups: readonly TokenRange[]): string[] {
        const texts = groups
            .flatMap((group) => this.splitByComma(group.start + 2, group.end - 2))
            .map((attribute) => this.source(attribute.start, attribute.end))
            .filter((text) => text !== '');
        return [...new Set(texts)];
    }

    #report({ first, last, attributes = [], body, ...construct }: Finding): void {
        const firstToken = this.tokens[first];
        const lastToken = this.tokens[last];
        // Without a last token, the construct is not finished yet
        if (firstToken === undefined || lastToken === undefined) {
            return;
        }
        this.#result.constructs.push({
            ...construct,
            startOffset: firstToken.start,
            endOffset: lastToken.end,
            startLine: firstToken.line,
            endLine: lastToken.endLine,
            attributes: this.#attributeTexts(attributes),
            bodyLine: body === undefined ? undefined : this.tokens[body]?.line,
        });
    }

    // region Statements

    /** Runs `parse` for the inside of a brace pair, i.e. the tokens `from` until `to`, unless they are nested too deep. */
    #scope(from: number, to: number, context: Context, parse: () => void): void {
        const first = this.tokens[from];
        if (this.#depth >= MAX_DEPTH || first === undefined) {
            return;
        }
        this.#depth++;
        this.#scopes.push({ start: first.start, end: this.tokens[to]?.start ?? Number.MAX_SAFE_INTEGER, context });
        parse();
        this.#depth--;
    }

    #statements(from: number, to: number, context: Context): void {
        this.#scope(from, to, context, () => {
            let index = from;
            while (index < to) {
                index = this.#statement(index, to, context);
            }
        });
    }

    /** Parses the inside of the braces at `open` and returns the index after them. */
    #body(open: number, context: Context): number {
        this.#statements(open + 1, this.pairOf(open), context);
        return this.pairOf(open) + 1;
    }

    /** Parses one statement or declaration and returns an index greater than `index`. */
    #statement(index: number, to: number, context: Context): number {
        return Math.max(this.#statementOrDeclaration(index, to, context), index + 1);
    }

    #statementOrDeclaration(index: number, to: number, context: Context): number {
        const next = this.text(index + 1);
        switch (this.text(index)) {
            case '{':
                return this.#bareBlock(index, context);
            case ';':
            case '}':
            case ')':
            case ']':
                return index + 1;
            case 'if':
                if (this.#isIf(index)) {
                    return this.#ifChain(index, to, context);
                }
                break;
            case 'else':
                return this.#nestedStatement(index + 1, to, context);
            case 'for':
                if (next === '(' || next === 'co_await') {
                    return this.#forLoop(index, to, context);
                }
                break;
            case 'while':
                if (next === '(') {
                    return this.#whileLoop(index, to, context);
                }
                break;
            case 'do':
                return this.#doLoop(index, to, context);
            case 'switch':
                if (next === '(') {
                    return this.#switchStatement(index, to, context);
                }
                break;
            case 'try':
                if (next === '{') {
                    return this.#tryStatement(index, context);
                }
                break;
            case 'catch':
                if (next === '(') {
                    return this.#catchClause(index, context);
                }
                break;
            case 'case':
            case 'default':
                if (this.#isCaseLabel(index)) {
                    return this.#caseColon(index, to) + 1;
                }
                break;
            case 'break':
                if (next === ';') {
                    this.#breakStatement(index, context);
                    return index + 2;
                }
                break;
            case 'namespace':
                return this.#namespace(index, index, to, context);
            case 'export':
                if (next === '{') {
                    return this.#body(index + 1, context);
                }
                if (next === 'namespace' || next === 'inline' || next === 'template') {
                    return index + 1;
                }
                break;
            case 'inline':
                if (next === 'namespace') {
                    return this.#namespace(index, index + 1, to, context);
                }
                break;
            case 'return':
            case 'co_return':
            case 'co_yield':
            case 'throw':
            case 'goto':
            case 'continue':
            case 'delete':
                return this.#expression(index + 1, to, context);
            case 'public':
            case 'private':
            case 'protected': {
                const end = this.#accessLabelEnd(index);
                if (end !== undefined) {
                    return end;
                }
                break;
            }
        }
        if (this.isName(index) && next === ':') {
            return index + 2;
        }
        return this.#declaration(index, to, context);
    }

    /** Parses the statement controlled by an `if` or a loop. Its braces belong to the controlling statement. */
    #nestedStatement(index: number, to: number, context: Context): number {
        if (index >= to) {
            return index;
        }
        if (this.text(index) === '{') {
            return this.#body(index, context);
        }
        if (this.#depth >= MAX_DEPTH) {
            return index + 1;
        }
        this.#depth++;
        const next = this.#statement(index, to, context);
        this.#depth--;
        return next;
    }

    /**
     * Skips an expression up to and including its `;`, looking for the statements nested in it. Also ends in front of a
     * statement keyword, since the `;` must be missing then.
     */
    #expression(from: number, to: number, context: Context): number {
        let index = from;
        while (index < to) {
            const symbol = this.text(index);
            if (symbol === ';') {
                return index + 1;
            }
            if (STATEMENT_KEYWORDS.has(symbol) && this.isIdentifier(index)) {
                return index;
            }
            index = this.#operand(index, context);
        }
        return to;
    }

    /** Looks for lambdas and statement blocks in the tokens `from` until `to`. */
    #nestedCode(from: number, to: number, context: Context): void {
        let index = from;
        while (index < to) {
            index = this.#operand(index, context);
        }
    }

    /** Skips one token or bracket group, looking for lambdas and statement blocks inside of it. */
    #operand(index: number, context: Context): number {
        const symbol = this.text(index);
        const close = this.pairOf(index);
        if ((symbol !== '(' && symbol !== '[' && symbol !== '{') || close === NONE) {
            return index + 1;
        }
        if (this.#depth >= MAX_DEPTH) {
            return close + 1;
        }
        this.#depth++;
        let next = close + 1;
        if (symbol === '[' && this.#isLambda(index)) {
            next = this.#lambda(index, context);
        } else if (close === this.tokens.length || this.#isStatementArgument(index)) {
            // An unclosed brace is more likely the start of a body than that of an initializer
            this.#statements(index + 1, close, { ...context, scope: 'FUNCTION' });
        } else {
            this.#nestedCode(index + 1, close, context);
        }
        this.#depth--;
        return next;
    }

    /** Whether the braces at `index` are statements passed to a macro, or a GNU statement expression `({ ... })`. */
    #isStatementArgument(index: number): boolean {
        if (this.text(index) !== '{' || (this.text(index - 1) !== '(' && this.text(index - 1) !== ',')) {
            return false;
        }
        let inside = index + 1;
        while (inside < this.pairOf(index)) {
            if (this.text(inside) === ';') {
                return true;
            }
            inside = this.skip(inside);
        }
        return false;
    }

    #breakStatement(index: number, context: Context): void {
        const token = this.tokens[index];
        if (token !== undefined && context.breakTarget !== 'SWITCH') {
            this.#result.exits.push({ line: token.line, offset: token.start, kind: 'BREAK', label: 'break' });
        }
    }

    /** Whether the `if` at `index` starts a statement, i.e. it is not a stray word in malformed code. */
    #isIf(index: number): boolean {
        const condition = this.#conditionStart(index);
        return this.text(condition) === '(' || (this.text(condition) === '{' && condition > index + 1);
    }

    #ifChain(start: number, to: number, context: Context): number {
        const attributes: TokenRange[] = [];
        const open = this.#conditionStart(start);
        const head = this.source(start, open);
        const hasCondition = this.text(open) === '(' && this.pairOf(open) !== NONE;
        const label = hasCondition ? `${head} (${this.#condition(open, this.pairOf(open))})` : head;

        let next = this.#ifBranch(start, to, context, attributes);
        while (next < to && this.text(next) === 'else') {
            if (this.text(next + 1) === 'if' && this.#isIf(next + 1)) {
                next = this.#ifBranch(next + 1, to, context);
            } else {
                next = this.#nestedStatement(next + 1, to, context);
                break;
            }
        }
        this.#report({ kind: 'CONTROL_FLOW', label, first: start, last: next - 1, attributes });
        return next;
    }

    #ifBranch(start: number, to: number, context: Context, attributes?: TokenRange[]): number {
        let index = this.#conditionStart(start);
        if (this.text(index) === '(') {
            index = this.#operand(index, context);
        }
        return this.#nestedStatement(this.skipAttributes(index, attributes), to, context);
    }

    /** Index after the `if`, `if constexpr`, `if !consteval`, or `if CONSTEXPR_MACRO` at `start`. */
    #conditionStart(start: number): number {
        const next = this.text(start + 1);
        if (next === 'constexpr' || next === 'consteval' || isMacroName(next)) {
            return start + 2;
        }
        return next === '!' && this.text(start + 2) === 'consteval' ? start + 3 : start + 1;
    }

    #forLoop(start: number, to: number, context: Context): number {
        const open = this.text(start + 1) === '(' ? start + 1 : start + 2;
        if (this.text(open) !== '(' || this.pairOf(open) === NONE) {
            return open;
        }
        const head = open === start + 1 ? 'for' : 'for co_await';
        return this.#loop(start, open, `${head} (${this.#condition(open, this.pairOf(open))})`, to, context);
    }

    #whileLoop(start: number, to: number, context: Context): number {
        const open = start + 1;
        if (this.pairOf(open) === NONE) {
            return open + 1;
        }
        return this.#loop(start, open, `while (${this.#condition(open, this.pairOf(open))})`, to, context);
    }

    #loop(start: number, open: number, label: string, to: number, context: Context): number {
        const attributes: TokenRange[] = [];
        const body = this.skipAttributes(this.#operand(open, context), attributes);
        const next = this.#nestedStatement(body, to, { ...context, breakTarget: 'LOOP' });
        this.#report({ kind: 'LOOP', label, first: start, last: next - 1, attributes });
        return next;
    }

    #doLoop(start: number, to: number, context: Context): number {
        let next = this.#nestedStatement(start + 1, to, { ...context, breakTarget: 'LOOP' });
        let label = 'do';
        if (this.text(next) === 'while' && this.text(next + 1) === '(' && this.pairOf(next + 1) !== NONE) {
            label = `do ... while (${this.#condition(next + 1, this.pairOf(next + 1))})`;
            next = this.#operand(next + 1, context);
            if (this.text(next) === ';') {
                next++;
            }
        }
        this.#report({ kind: 'LOOP', label, first: start, last: next - 1 });
        return next;
    }

    #switchStatement(start: number, to: number, context: Context): number {
        const open = start + 1;
        if (this.pairOf(open) === NONE) {
            return open + 1;
        }
        const inside: Context = { ...context, breakTarget: 'SWITCH' };
        const attributes: TokenRange[] = [];
        const block = this.skipAttributes(this.#operand(open, context), attributes);
        let next: number;
        if (this.text(block) === '{') {
            this.#caseGroups(block + 1, Math.min(this.pairOf(block), this.tokens.length), inside);
            next = this.pairOf(block) + 1;
        } else {
            next = this.#nestedStatement(block, to, inside);
        }
        const label = `switch (${this.#condition(open, this.pairOf(open))})`;
        this.#report({ kind: 'CONTROL_FLOW', label, first: start, last: next - 1, attributes });
        return next;
    }

    /** Parses the body of a `switch`: successive labels and the statements up to the next label form one group. */
    #caseGroups(from: number, to: number, context: Context): void {
        this.#scope(from, to, context, () => {
            let index = from;
            while (index < to) {
                index = this.#isCaseLabel(index) ? this.#caseGroup(index, to, context) : this.#statement(index, to, context);
            }
        });
    }

    #caseGroup(start: number, to: number, context: Context): number {
        let index = start;
        const labels: string[] = [];
        while (index < to && this.#isCaseLabel(index)) {
            const colon = this.#caseColon(index, to);
            labels.push(this.text(index) === 'default' ? 'default' : this.source(index + 1, colon));
            index = colon + 1;
        }
        const firstStatement = index;
        while (index < to && !this.#isCaseLabel(index)) {
            // Braces around the whole group are part of it, not a scope of their own
            const isGroupBody = index === firstStatement && this.text(index) === '{';
            index = isGroupBody ? this.#body(index, context) : this.#statement(index, to, context);
        }
        const values = compactLabel(labels.join(', '), CONDITION_LENGTH);
        this.#report({
            kind: 'CONTROL_FLOW',
            label: labels[0] === 'default' ? `${values}: ...` : `case ${values}: ...`,
            first: start,
            last: index - 1,
            isCaseGroup: true,
        });
        return index;
    }

    #isCaseLabel(index: number): boolean {
        switch (this.text(index)) {
            case 'case':
                return this.#caseColon(index, this.tokens.length) !== NONE;
            case 'default':
                return this.text(index + 1) === ':';
            default:
                return false;
        }
    }

    #caseColon(start: number, to: number): number {
        let index = start + 1;
        let conditionals = 0;
        while (index < to) {
            switch (this.text(index)) {
                case '?':
                    conditionals++;
                    break;
                case ':':
                    if (conditionals-- === 0) {
                        return index;
                    }
                    break;
                case ';':
                case '{':
                case '}':
                case ')':
                case ']':
                    return NONE;
            }
            index = this.skip(index);
        }
        return NONE;
    }

    #tryStatement(start: number, context: Context): number {
        const caught: string[] = [];
        const next = this.#handlers(this.#body(start + 1, context), context, caught);
        this.#report({
            kind: 'ERROR',
            label: caught.length === 0 ? 'try' : 'try / catch',
            first: start,
            last: next - 1,
            details: catchDetails(caught),
        });
        return next;
    }

    /** Parses the `catch` clauses at `from`, adding the types they handle to `caught`. */
    #handlers(from: number, context: Context, caught: string[]): number {
        let next = from;
        while (this.text(next) === 'catch' && this.text(next + 1) === '(') {
            const type = this.caughtType(next + 1);
            if (type !== undefined) {
                caught.push(type);
            }
            next = this.#catchClause(next, context);
        }
        return next;
    }

    #catchClause(start: number, context: Context): number {
        const open = start + 1;
        if (this.pairOf(open) === NONE) {
            return open + 1;
        }
        const block = this.pairOf(open) + 1;
        if (this.text(block) !== '{') {
            return block;
        }
        const next = this.#body(block, context);
        const label = `catch (${this.#condition(open, this.pairOf(open))})`;
        this.#report({ kind: 'ERROR', label, first: start, last: next - 1, body: block });
        return next;
    }

    #bareBlock(start: number, context: Context): number {
        if (context.scope === 'FUNCTION') {
            const last = this.pairOf(start);
            const guards = this.guards(start + 1, Math.min(last, this.tokens.length));
            const [guard] = guards;
            if (guard === undefined) {
                this.#report({ kind: 'CONTROL_FLOW', label: 'scope', first: start, last });
            } else {
                this.#report({
                    kind: 'RESOURCE',
                    label: `scope: ${compactLabel(guard.call, CONDITION_LENGTH)}`,
                    first: start,
                    last,
                    details: [`Manages: ${guards.map(({ declaration }) => declaration).join('; ')}`],
                });
            }
        }
        return this.#body(start, context);
    }

    // endregion

    // region Declarations

    #namespace(start: number, keyword: number, to: number, context: Context): number {
        let index = this.skipAttributes(keyword + 1);
        const names: string[] = [];
        const nameStart = index;
        while (this.isName(index)) {
            names.push(this.text(index++));
            if (this.text(index) !== '::') {
                break;
            }
            index++;
            if (this.text(index) === 'inline') {
                index++;
            }
        }
        const nameEnd = index;
        while (index < to && !NAMESPACE_TERMINATORS.has(this.text(index))) {
            index = this.skip(index);
        }
        if (this.text(index) !== '{') {
            return this.#expression(index, to, context);
        }

        const name = this.source(nameStart, nameEnd);
        this.#report({
            kind: 'TYPE',
            label: `namespace ${name || '(anonymous)'}`,
            first: start,
            last: this.pairOf(index),
            isDeclaration: true,
            header: this.source(start, index),
            symbolName: name || undefined,
        });
        const path = (names.length === 0 ? [''] : names).map((it) => ({ name: it, isNamespace: true }));
        return this.#body(index, nested(context, 'NAMESPACE', path));
    }

    /** End of `public:` or `private slots:` at `index`, or `undefined` if it is something else. */
    #accessLabelEnd(index: number): number | undefined {
        if (this.text(index + 1) === ':') {
            return index + 2;
        }
        return this.isName(index + 1) && this.text(index + 2) === ':' ? index + 3 : undefined;
    }

    #prefix(start: number, to: number): Prefix {
        const templates: string[] = [];
        const attributes: TokenRange[] = [];
        let index = start;
        while (index < to) {
            const isTemplate = this.text(index) === 'template' && this.text(index + 1) === '<';
            const angle = isTemplate ? this.closeAngle(index + 1) : NONE;
            if (angle !== NONE) {
                const parameters = index + 1;
                index = angle + 1;
                if (this.text(index) === 'requires') {
                    index = this.constraint(index + 1);
                }
                templates.push(this.source(parameters, index));
            } else if (this.isAttribute(index)) {
                index = this.skipAttributes(index, attributes);
            } else {
                break;
            }
        }
        return { start, next: index, templates, attributes };
    }

    #declaration(start: number, to: number, context: Context): number {
        const prefix = this.#prefix(start, to);
        const first = prefix.next;
        if (first >= to) {
            return to;
        }
        const symbol = this.text(first);
        if (first > start && (STATEMENT_KEYWORDS.has(symbol) || symbol === '{')) {
            return this.#statement(first, to, context);
        }
        if (symbol === 'concept' || symbol === 'using') {
            const end = this.#aliasEnd(prefix, to, context);
            if (end !== undefined) {
                return end;
            }
        } else if (symbol === 'extern' && this.text(first + 2) === '{' && this.tokens[first + 1]?.type === 'STRING') {
            const label = this.source(first, first + 2);
            this.#report({ kind: 'TYPE', label, first: start, last: this.pairOf(first + 2), header: label });
            return this.#body(first + 2, context);
        }
        const macroEnd = this.#macroStatementEnd(first, to, context);
        if (macroEnd !== undefined) {
            this.#nestedCode(first, macroEnd, context);
            return macroEnd;
        }
        return this.#declarators(prefix, to, context);
    }

    /** Parses `concept Name = ...;` and `using Name = ...;`. */
    #aliasEnd(prefix: Prefix, to: number, context: Context): number | undefined {
        const name = prefix.next + 1;
        const attributes = [...prefix.attributes];
        const equals = this.skipAttributes(name + 1, attributes);
        if (!this.isName(name) || this.text(equals) !== '=') {
            return undefined;
        }
        const next = this.#expression(equals + 1, to, context);
        if (this.text(next - 1) !== ';') {
            return next;
        }
        const header = this.source(prefix.next, name + 1);
        this.#report({
            kind: 'TYPE',
            label: header,
            first: prefix.start,
            last: next - 1,
            isDeclaration: true,
            header,
            symbolName: this.text(name),
            attributes,
            details: templateDetails(prefix),
        });
        return next;
    }

    /**
     * End of a macro invocation at `first` that is a statement of its own despite lacking a `;`, e.g. `Q_OBJECT` or
     * `DISALLOW_COPY(Foo)`: an upper-case name with nothing else on its line. Without arguments it could also be a return
     * type or an export macro of the next line, which outside of classes is assumed unless a line is left blank.
     */
    #macroStatementEnd(first: number, to: number, context: Context): number | undefined {
        if (!this.isName(first) || !isMacroName(this.text(first))) {
            return undefined;
        }
        const hasArguments = this.text(first + 1) === '(' && this.pairOf(first + 1) !== NONE;
        const next = hasArguments ? this.pairOf(first + 1) + 1 : first + 1;
        const nextToken = this.tokens[next];
        const last = this.tokens[next - 1];
        if (next >= to || nextToken === undefined || last === undefined) {
            return undefined;
        }
        if (!this.isIdentifier(next) && nextToken.text !== '~' && !this.isAttribute(next)) {
            return undefined;
        }
        if (SIGNATURE_KEYWORDS.has(nextToken.text)) {
            return undefined;
        }
        const minDistance = hasArguments || context.scope === 'CLASS' ? 1 : 2;
        return nextToken.line - last.endLine >= minDistance ? next : undefined;
    }

    /**
     * Parses a declaration or expression statement. The first `name(...)` is taken for a function's name and parameter
     * list until something contradicts it; what follows decides whether a `{` opens a body or an initializer.
     */
    #declarators(prefix: Prefix, to: number, context: Context): number {
        const first = prefix.next;
        const attributes = [...prefix.attributes];
        const angles = new Map<number, number>();
        let operator: OperatorName | undefined;
        let declarator: Declarator | undefined;
        let signatureEnd: number | undefined;
        let isSignature = true;
        let hasTrailingType = false;

        /** The function whose body may follow, or `undefined` if the tokens so far are no function's signature. */
        const definable = (): Declarator | undefined => {
            if (declarator === undefined || !isSignature) {
                return undefined;
            }
            return context.scope !== 'FUNCTION' || this.hasReturnType(first, declarator) ? declarator : undefined;
        };
        const define = (defined: Declarator, body: number, headerEnd: number): number =>
            this.#functionDefinition(
                { prefix, attributes, declarator: defined, headerEnd: signatureEnd ?? headerEnd, isTryBlock: signatureEnd !== undefined },
                body,
                context,
            );

        let index = first;
        while (index < to) {
            const symbol = this.text(index);
            switch (symbol) {
                case ';':
                    if (isSignature && declarator !== undefined) {
                        this.#declareFunction(prefix, declarator, index, context);
                    }
                    return index + 1;
                case '=':
                    if (
                        declarator !== undefined &&
                        isSignature &&
                        this.text(index + 2) === ';' &&
                        PURE_SPECIFIERS.has(this.text(index + 1))
                    ) {
                        this.#declareFunction(prefix, declarator, index + 2, context);
                        return index + 3;
                    }
                    return this.#expression(index + 1, to, context);
                case '(':
                    if (this.pairOf(index) !== NONE && isSignature) {
                        const candidate =
                            this.declarator(first, index, angles, operator) ??
                            (declarator === undefined ? this.functionReturningPointer(index) : undefined);
                        const isReplaceable =
                            declarator === undefined || (isMacroName(declarator.name) && declarator.qualifiers.length === 0);
                        if (candidate !== undefined && isReplaceable && (declarator === undefined || !isMacroName(candidate.name))) {
                            declarator = candidate;
                        }
                    }
                    index = this.#operand(index, context);
                    continue;
                case '[':
                    if (this.isAttribute(index)) {
                        index = this.skipAttributes(index, attributes);
                    } else {
                        isSignature &&= declarator === undefined;
                        index = this.#operand(index, context);
                    }
                    continue;
                case '<': {
                    const angle = index > first && this.isIdentifier(index - 1) ? this.closeAngle(index) : NONE;
                    if (angle !== NONE) {
                        angles.set(angle, index);
                        index = angle + 1;
                        continue;
                    }
                    isSignature &&= declarator === undefined;
                    break;
                }
                case '{': {
                    const defined = definable();
                    if (defined !== undefined) {
                        return define(defined, index, index);
                    }
                    const end = this.#macroBlock(first, isSignature ? declarator : undefined, index, to, context);
                    if (end !== undefined) {
                        return end;
                    }
                    index = this.#operand(index, context);
                    continue;
                }
                case ':': {
                    const defined = definable();
                    const body = defined === undefined ? NONE : this.constructorBody(index + 1, to);
                    if (defined !== undefined && body !== NONE) {
                        this.#nestedCode(index + 1, body, context);
                        return define(defined, body, index);
                    }
                    break;
                }
                case '->':
                    hasTrailingType = true;
                    break;
                case 'try':
                    if (declarator !== undefined) {
                        signatureEnd = index;
                    }
                    break;
                case 'throw':
                    if (declarator !== undefined && this.text(index + 1) === '(') {
                        this.#exceptionSpecifications.add(index);
                    }
                    break;
                case 'requires':
                    if (declarator !== undefined) {
                        index = Math.max(this.constraint(index + 1), index + 1);
                        continue;
                    }
                    break;
                case 'operator': {
                    const end = this.operatorEnd(index, to);
                    const separator = this.isIdentifier(index + 1) ? ' ' : '';
                    operator = { start: index, name: `operator${separator}${this.source(index + 1, end)}` };
                    index = end;
                    continue;
                }
                case 'class':
                case 'struct':
                case 'union':
                case 'enum':
                    if (declarator === undefined) {
                        const end = this.#typeDefinition(prefix, attributes, index, to, context);
                        if (end !== undefined) {
                            return end;
                        }
                    }
                    break;
            }
            if (index > first && this.#startsNewStatement(index, declarator !== undefined && !hasTrailingType, context)) {
                const isOnNewLine = (this.tokens[index]?.line ?? 0) > (this.tokens[index - 1]?.endLine ?? 0);
                // `EXPORT(x) void run() {`: what looked like a function is a macro in front of the real declaration
                if (!DECLARATION_KEYWORDS.has(symbol) || isOnNewLine) {
                    return index;
                }
                declarator = undefined;
            }
            if (declarator !== undefined && !this.isIdentifier(index) && !SIGNATURE_PUNCTUATORS.has(symbol)) {
                isSignature = false;
            }
            index++;
        }
        return to;
    }

    /** Whether the token at `index` cannot continue a declaration, so that a `;` must be missing in front of it. */
    #startsNewStatement(index: number, isAfterParameters: boolean, context: Context): boolean {
        const word = this.text(index);
        const previous = this.text(index - 1);
        if (!this.isIdentifier(index) || previous === '::' || previous === '.' || previous === '->') {
            return false;
        }
        switch (word) {
            case 'try':
                return context.scope === 'FUNCTION';
            case 'namespace':
                return previous !== 'using';
            case 'template':
                return this.text(index + 1) === '<';
            case 'public':
            case 'private':
            case 'protected':
                return context.scope === 'CLASS' && this.#accessLabelEnd(index) !== undefined;
            default:
                return STATEMENT_KEYWORDS.has(word) || (isAfterParameters && DECLARATION_KEYWORDS.has(word));
        }
    }

    #functionDefinition(
        signature: {
            readonly prefix: Prefix;
            readonly attributes: readonly TokenRange[];
            readonly declarator: Declarator;
            readonly headerEnd: number;
            readonly isTryBlock: boolean;
        },
        body: number,
        context: Context,
    ): number {
        const { prefix, attributes, declarator, headerEnd, isTryBlock } = signature;
        const { name, nameStart, unqualifiedStart, open, close } = declarator;
        const inside = nested(context, 'FUNCTION');
        const caught: string[] = [];
        let next = this.#body(body, inside);
        if (isTryBlock) {
            next = this.#handlers(next, inside, caught);
        }

        // `TEST(Suite, Name) { ... }` and the like: the macro's arguments are what identifies the function
        const isMacro =
            context.scope === 'NAMESPACE' && nameStart === prefix.next && declarator.qualifiers.length === 0 && isMacroName(name);
        this.#report({
            kind: 'FUNCTION',
            label: isMacro ? `${name}(${this.#condition(open, close)})` : `${this.source(nameStart, unqualifiedStart)}${name}(...)`,
            first: prefix.start,
            last: next - 1,
            isDeclaration: true,
            header: this.sourceWithout(prefix.next, headerEnd, attributes),
            symbolName: isMacro ? this.macroSymbol(declarator) : name,
            attributes,
            details: [...templateDetails(prefix), ...catchDetails(caught)],
            function: this.#declareFunction(prefix, declarator, next - 1, context),
        });
        return next;
    }

    /** Records a function for header lookups; `last` is the index of its last token. */
    #declareFunction(prefix: Prefix, declarator: Declarator, last: number, context: Context): CppFunction | undefined {
        const firstToken = this.tokens[prefix.start];
        const lastToken = this.tokens[last];
        if (context.scope === 'FUNCTION' || firstToken === undefined || lastToken === undefined) {
            return undefined;
        }
        const isFree = context.scope === 'NAMESPACE' && declarator.qualifiers.length === 0;
        const specifiers = this.tokens.slice(prefix.next, declarator.nameStart);
        const declared: CppFunction = {
            path: [...context.path, ...declarator.qualifiers.map((name) => ({ name, isNamespace: false }))],
            name: declarator.name,
            parameterTypes: this.parameterTypes(declarator),
            hasInternalLinkage: isFree && specifiers.some(({ text }) => text === 'static'),
            startLine: firstToken.line,
            endLine: lastToken.endLine,
        };
        this.#result.functions.push(declared);
        return declared;
    }

    /**
     * Parses `NAME(...) { ... }` and `NAME { ... }` where a statement is expected: a loop such as `Q_FOREACH`, or another
     * macro taking a block such as `SECTION("...")`. Returns `undefined` if the braces are an initializer.
     */
    #macroBlock(first: number, declarator: Declarator | undefined, open: number, to: number, context: Context): number | undefined {
        const hasArguments = declarator?.nameStart === first && declarator.close === open - 1;
        const hasName = this.isName(first) && open === first + 1 && !this.#continuesExpression(this.pairOf(open) + 1, to);
        if (!hasArguments && !hasName) {
            return undefined;
        }
        if (context.scope !== 'FUNCTION') {
            return this.#body(open, context);
        }

        const name = this.text(first);
        const isLoop = LOOP_MACRO.test(name);
        const inside: Context = isLoop ? { ...context, breakTarget: 'LOOP' } : context;
        let next = this.#body(open, inside);
        while (next < to && this.text(next) === 'else') {
            next = this.#nestedStatement(next + 1, to, inside);
        }
        this.#report({
            kind: isLoop ? 'LOOP' : 'CONTROL_FLOW',
            label: hasArguments ? `${name}(${this.#condition(first + 1, open - 1)})` : name,
            first,
            last: next - 1,
        });
        return next;
    }

    #continuesExpression(index: number, to: number): boolean {
        return index < to && !this.isIdentifier(index) && this.text(index) !== '{' && this.text(index) !== '~';
    }

    /** Parses the class, struct, union, or enum whose keyword is at `keyword`, or returns `undefined` if it has no body. */
    #typeDefinition(prefix: Prefix, attributes: TokenRange[], keyword: number, to: number, context: Context): number | undefined {
        const isEnum = this.text(keyword) === 'enum';
        const isScopedEnum = isEnum && (this.text(keyword + 1) === 'class' || this.text(keyword + 1) === 'struct');
        const afterKeywords = keyword + (isScopedEnum ? 2 : 1);
        const kindLabel = this.source(keyword, afterKeywords);

        const names: TokenRange[] = [];
        const ownAttributes: TokenRange[] = [];
        const open = this.#typeBody(afterKeywords, to, names, ownAttributes);
        if (open === undefined) {
            return undefined;
        }
        const textOf = ({ start, end }: TokenRange): string => this.source(start, end);
        const isMacro = (range: TokenRange): boolean => isMacroName(textOf(range));
        // `struct stat info{};` declares a variable, whereas `class EXPORT Foo {` starts with a macro
        const [firstName, ...otherNames] = names;
        if (context.scope === 'FUNCTION' && firstName !== undefined && otherNames.length > 0 && !isMacro(firstName)) {
            return undefined;
        }

        const close = this.pairOf(open);
        attributes.push(...ownAttributes);
        const name = names.findLast((range) => !isMacro(range)) ?? names.at(-1);
        // `typedef struct { ... } Point;` is known by the name after its body
        const alias = name === undefined && this.isName(close + 1) ? this.text(close + 1) : undefined;
        const displayName = name === undefined ? alias : textOf(name);
        const components = name === undefined ? [alias ?? ''] : this.components(name);
        const header = this.sourceWithout(prefix.next, open, attributes);
        this.#report({
            kind: 'TYPE',
            label: displayName === undefined ? kindLabel : `${kindLabel} ${displayName}`,
            first: prefix.start,
            last: close,
            isDeclaration: true,
            header: alias === undefined ? header : `${header} ${alias}`,
            symbolName: components.at(-1) || undefined,
            attributes,
            details: templateDetails(prefix),
        });
        if (!isEnum) {
            this.#body(open, nested(context, 'CLASS', components.map((component) => ({ name: component, isNamespace: false }))));
        }

        const next = close + 1;
        if (this.text(next) === ';') {
            return next + 1;
        }
        const isOnSameLine = next < to && this.tokens[next]?.line === this.tokens[close]?.endLine;
        return isOnSameLine ? this.#expression(next, to, context) : next;
    }

    /**
     * Index of the `{` opening the body of the type whose name should be at `from`, or `undefined` if there is none. Adds
     * everything that may be the type's name to `names`.
     */
    #typeBody(from: number, to: number, names: TokenRange[], attributes: TokenRange[]): number | undefined {
        let index = from;
        while (index < to && this.text(index) !== '{') {
            const symbol = this.text(index);
            const next = this.text(index + 1);
            if (this.isAttribute(index)) {
                index = this.skipAttributes(index, attributes);
            } else if (symbol === ':') {
                while (index < to && this.text(index) !== '{') {
                    if (this.text(index) === ';') {
                        return undefined;
                    }
                    index = this.skipType(index);
                }
            } else if (symbol === '(') {
                // Arguments of `alignas`, `__attribute__`, or an export macro; otherwise a function's parameters
                const isMacroArgument = this.isName(index - 1) && isMacroName(this.text(index - 1));
                if (this.pairOf(index) === NONE || (this.isName(index - 1) && !isMacroArgument)) {
                    return undefined;
                }
                if (isMacroArgument) {
                    names.pop();
                }
                index = this.pairOf(index) + 1;
            } else if (names.length > 0 && symbol === 'final' && (next === '{' || next === ':')) {
                index++;
            } else if (this.isName(index) || symbol === '::') {
                const end = this.qualifiedId(index);
                if (end === index) {
                    return undefined;
                }
                names.push({ start: index, end });
                index = end;
            } else if (TYPE_PREFIX_KEYWORDS.has(symbol)) {
                index++;
            } else {
                return undefined;
            }
        }
        return index < to ? index : undefined;
    }

    // endregion

    // region Lambdas

    #isLambda(open: number): boolean {
        const close = this.pairOf(open);
        if (close === NONE || this.isAttribute(open) || !LAMBDA_FOLLOWERS.has(this.text(close + 1))) {
            return false;
        }
        const previous = this.tokens[open - 1];
        switch (previous?.type) {
            case undefined:
                return true;
            case 'IDENTIFIER':
                return EXPRESSION_KEYWORDS.has(previous.text);
            case 'PUNCTUATOR':
                return (
                    previous.text !== ')' &&
                    previous.text !== ']' &&
                    previous.text !== '>' &&
                    // A structured binding: `auto&& [key, value]{entry}`
                    !(previous.text.startsWith('&') && this.text(open - 2) === 'auto')
                );
            default:
                return false;
        }
    }

    #lambda(start: number, context: Context): number {
        const afterCaptures = this.pairOf(start) + 1;
        this.#nestedCode(start + 1, afterCaptures - 1, context);
        const open = this.#lambdaBody(afterCaptures);
        if (open === undefined) {
            return afterCaptures;
        }
        const next = this.#body(open, nested(context, 'FUNCTION'));
        const variable = this.text(start - 1) === '=' && this.isName(start - 2) ? `${this.text(start - 2)} = ` : '';
        this.#report({
            kind: 'CLOSURE',
            label: `${variable}${compactLabel(this.source(start, open), CONDITION_LENGTH)} { ... }`,
            first: start,
            last: next - 1,
            body: open,
        });
        return next;
    }

    /** Index of the `{` opening the body of the lambda whose captures end in front of `from`, if there is one. */
    #lambdaBody(from: number): number | undefined {
        let index = this.text(from) === '<' ? this.skipType(from) : from;
        while (index < this.tokens.length && this.text(index) !== '{') {
            const symbol = this.text(index);
            const angle = symbol === '<' ? this.closeAngle(index) : NONE;
            if (symbol === 'throw') {
                this.#exceptionSpecifications.add(index);
            }
            if (symbol === 'requires') {
                index = Math.max(this.constraint(index + 1), index + 1);
            } else if (this.isAttribute(index)) {
                index = this.skipAttributes(index);
            } else if (angle !== NONE) {
                index = angle + 1;
            } else if (this.isIdentifier(index) || symbol === '->' || TYPE_PUNCTUATORS.has(symbol)) {
                index = this.skip(index);
            } else {
                return undefined;
            }
        }
        return index < this.tokens.length ? index : undefined;
    }

    // endregion
}

function catchDetails(types: readonly string[]): string[] {
    return types.length === 0 ? [] : [`Catches: ${[...new Set(types)].join(' | ')}`];
}

function templateDetails({ templates }: Prefix): string[] {
    const joined = templates.filter((parameters) => parameters !== '<>').join(' ');
    return joined === '' ? [] : [`Template: ${ellipsized(joined, TEMPLATE_LENGTH)}`];
}
