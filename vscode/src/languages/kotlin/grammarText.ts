import type { ExtractedAnnotation } from '../../core/lang/annotationBadges.ts';
import type { OffsetRange } from '../../core/lang/languageSupport.ts';
import { collapseWhitespace, isBlank, isWhitespace, removePrefix } from '../../core/text.ts';
import { type LexedKotlin, lexKotlin, type Token } from './lexer.ts';

/** Kotlin source rewritten for the grammar, along with what the grammar does not get to see. */
export interface GrammarText {
    /** Has the length of the original text, so that all offsets are valid there, except for missing brackets at the end. */
    readonly text: string;
    readonly comments: readonly OffsetRange[];
    /** Hidden type arguments and the like, from their start to their end. */
    readonly hiddenArguments: ReadonlyMap<number, number>;
    /** What precedes a declaration or an annotated expression, by the offset of the first visible token. */
    readonly prefixes: ReadonlyMap<number, DeclarationPrefix>;
    readonly tokens: readonly Token[];
    /** Indexes of the braces around the members of types. */
    readonly typeBodies: ReadonlySet<number>;
}

/** Hidden beginning of a declaration or an annotated expression. */
export interface DeclarationPrefix {
    readonly start: number;
    /** Start of the first token that does not belong to an annotation. */
    readonly keywordStart: number;
    readonly annotations: readonly SourceAnnotation[];
    /** Context parameters, and modifiers of accessors. */
    readonly modifiers: readonly OffsetRange[];
}

/** Badges of an annotation, of which there are several for `@[A B]`, and its place in the source. */
export interface SourceAnnotation extends OffsetRange {
    readonly badges: readonly ExtractedAnnotation[];
}

/** Everything in front of the keyword or name of a declaration. */
interface Prefix {
    readonly annotations: readonly SourceAnnotation[];
    /** Index of the token behind those annotations that nothing else precedes. */
    readonly annotationsEnd: number;
    readonly contexts: readonly OffsetRange[];
    /** Indexes of the modifiers. */
    readonly modifiers: readonly number[];
    /** Index of the first token behind the prefix. */
    readonly end: number;
}

/** Keywords introducing a declaration. */
const DECLARATION_KEYWORDS: ReadonlySet<string> = new Set([
    'class', 'interface', 'object', 'fun', 'val', 'var', 'typealias', 'constructor', 'init',
]);

/** Modifiers, which are ordinary names anywhere else. */
const MODIFIERS: ReadonlySet<string> = new Set([
    'public', 'private', 'protected', 'internal', 'enum', 'annotation', 'data', 'value', 'inner', 'sealed', 'inline',
    'open', 'final', 'abstract', 'override', 'lateinit', 'const', 'operator', 'infix', 'external', 'expect', 'actual',
    'tailrec', 'suspend', 'companion',
]);

/** Modifiers in front of the name of a parameter. */
const PARAMETER_MODIFIERS: ReadonlySet<string> = new Set(['vararg', 'noinline', 'crossinline']);

/** Other names that the grammar may take for keywords. */
const SOFT_KEYWORDS: ReadonlySet<string> = new Set([
    'init', 'constructor', 'get', 'set', 'by', 'where', 'catch', 'finally', 'dynamic',
]);

/** Names that the grammar takes for keywords at the beginning of a line or behind `return`. */
const NAMES_LIKE_KEYWORDS = /^(?:import|(?:constructor|by|where|else|as|in|get|set)[\d_])./;

/** What may occur between the angle brackets of type arguments, besides names. */
const TYPE_TOKENS: ReadonlySet<string> = new Set(['.', ',', '?', '*', '->', '(', ')', ':', '&', '<', '>']);

/** Tokens that can only be followed by an expression, a type, or a name. */
const BEFORE_NAMES: ReadonlySet<string> = new Set([
    '.', '?.', '::', '=', '==', '!=', '===', '!==', '<', '<=', '>=', '+', '-', '*', '/', '%', '?:', '&&', '||', '!', '..', '..<',
    '+=', '-=', '*=', '/=', '%=', 'return', 'throw', 'in', 'is', 'as', 'val', 'var', 'fun', 'package', 'import',
]);

/** Tokens at the end of a line that continue an expression or a list of types in the next one. */
const CONTINUES_IN_NEXT_LINE: ReadonlySet<string> = new Set([
    '&&', '||', '==', '!=', '===', '!==', '<', '>', '<=', '>=', '+', '-', '*', '/', '%', '?:', '.', '?.', '..', '..<', '!', '(', ',',
    ':', 'in', 'is', 'as', 'if', 'by',
]);

/** Tokens at the start of a line that continue the previous one. */
const CONTINUES_PREVIOUS_LINE: ReadonlySet<string> = new Set(['&&', '||', '?:', '.', '?.', ')', ',', ':']);

const PREFIX_OPERATORS: ReadonlySet<string> = new Set(['!', '-', '+', '++', '--']);

const KEYWORDS_BEFORE_EXPRESSIONS: ReadonlySet<string> = new Set(['return', 'throw', 'in', 'else', 'if', 'when', 'do']);

/** Keywords that may follow the annotations of a file. */
const FILE_KEYWORDS: ReadonlySet<string> = new Set(['package', 'import']);

/** Keywords followed by a parenthesized head and a body. */
const CONTROL_KEYWORDS: ReadonlySet<string> = new Set(['if', 'for', 'while', 'when']);

/** What no token of Kotlin starts with, such as a backtick without a counterpart. The parser may never get past it. */
const STRAY_CHARACTER = /^[^\p{L}\p{Nl}\p{Nd}_"{}()[\]<>.,;:?!@=+\-*/%&|]$/u;

/** Kept because the text is needed twice in a row, for parsing and for reading the tree. */
let latest: { readonly source: string; readonly result: GrammarText } | undefined;

/**
 * Rewrites Kotlin source so that the grammar understands it, replacing characters one by one.
 *
 * The grammar does not know some constructs (guards in `when`, context parameters, `$$"..."`), rejects soft keywords used as
 * names, and is confused by comments and line breaks where it does not expect them. Worse, it silently takes annotated
 * declarations for expressions, type arguments for comparisons, and the body of a class for a lambda. Rewriting removes
 * whatever leaves it a choice. What gets replaced by white space is read from the original text instead.
 */
export function grammarTextOf(source: string): GrammarText {
    if (latest?.source !== source) {
        latest = { source, result: rewrite(source) };
    }
    return latest.result;
}

function rewrite(source: string): GrammarText {
    const lexed = lexKotlin(source);
    const rewriter = new Rewriter(lexed);
    const text = rewriter.rewrite();
    const { hiddenArguments, prefixes, typeBodies } = rewriter;
    return { text, comments: lexed.comments, hiddenArguments, prefixes, tokens: lexed.tokens, typeBodies };
}

class Rewriter {
    readonly hiddenArguments = new Map<number, number>();
    readonly prefixes = new Map<number, DeclarationPrefix>();
    readonly typeBodies = new Set<number>();
    readonly #source: string;
    readonly #lexed: LexedKotlin;
    readonly #tokens: readonly Token[];
    /** The text as UTF-16 code units. */
    readonly #chars: string[];
    /** Indexes of the brackets around the current token, outermost first. */
    readonly #enclosing: number[] = [];
    /** Index of the first keyword or name of the current declaration. */
    #prefixEnd = 0;
    /** Indexes of the modifiers that belong to a declaration. */
    readonly #modifiers = new Set<number>();

    constructor(lexed: LexedKotlin) {
        this.#source = lexed.text;
        this.#lexed = lexed;
        this.#tokens = lexed.tokens;
        this.#chars = lexed.text.split('');
    }

    rewrite(): string {
        for (const comment of this.#lexed.comments) {
            this.#blank(comment.start, comment.end);
        }
        this.#rewriteDollarStrings();
        for (const [index, token] of this.#tokens.entries()) {
            this.#trackBrackets(token, index);
            // Hidden together with a token before
            if (this.#chars[token.start] !== ' ') {
                this.#rewriteToken(token, index);
            }
        }
        return this.#chars.join('');
    }

    #trackBrackets(token: Token, index: number): void {
        if (token.partner !== undefined && token.partner > index) {
            this.#enclosing.push(index);
        } else if (token.partner !== undefined) {
            this.#enclosing.splice(this.#enclosing.lastIndexOf(token.partner));
        }
    }

    #rewriteToken(token: Token, index: number): void {
        const { text } = token;
        const isIncomplete = text === '@' && this.#tokens[index + 1]?.start !== token.end;
        if (isIncomplete || (token.type === 'other' && STRAY_CHARACTER.test(text))) {
            this.#blankToken(index);
            return;
        }
        if (index >= this.#prefixEnd && this.#hidePrefix(index)) {
            return;
        }
        if (token.startsLine && ['(', '[', '::', 'is', 'in', '!'].includes(text)) {
            this.#startStatement(token, index);
        }
        if (token.type === 'identifier') {
            this.#rewriteWord(token, index);
        } else if (text === '->') {
            this.#blankGuard(index);
        } else if (text === '<') {
            this.#hideTypeArguments(index);
        } else if (text === '{') {
            this.#hideDestructuredType(index);
        } else if (text === '[') {
            this.#rewriteSquareBrackets(token, index);
        } else if ((text === ',' && this.#text(index + 1) === '>') || (text === '?' && this.#text(index + 1) === '::')) {
            this.#blankToken(index);
        } else if (text === '(' && ['val', 'var'].includes(this.#text(index + 1) ?? '')) {
            this.#rewriteNamedDestructuring(token, index);
        } else if (text === ';') {
            this.#rewriteSemicolon(token, index);
        } else if (token.partner === undefined && [')', ']', '}'].includes(text)) {
            // Closes nothing
            this.#blankToken(index);
        } else if (text === '}') {
            this.#breakLineBefore(index);
        } else if (PREFIX_OPERATORS.has(text) && this.#isPrefix(index)) {
            // `!a.b()` negates `a` according to the grammar, and `!index` starts with `!in`
            this.#blankToken(index);
        }
    }

    #rewriteWord(token: Token, index: number): void {
        const { text } = token;
        if ((text === 'class' && this.#text(index - 1) !== '::') || text === 'interface' || text === 'object') {
            this.#rewriteTypeHeader(index);
        } else if (CONTROL_KEYWORDS.has(text)) {
            this.#rewriteControlHead(token, index);
        } else if (text === 'else' && this.#text(index + 1) !== '->') {
            this.#joinLines(index + 1);
        } else if ((text === 'catch' || text === 'finally') && this.#isKeyword(index)) {
            this.#joinLines(index);
        } else if (text === 'context' && this.#hideContextOfType(index)) {
            return;
        } else if (text.startsWith('`')) {
            // Names in backticks may contain anything
            this.#fill(token.start, token.end, '_');
        } else if (this.#text(index - 1) !== '@') {
            const isModifier = this.#modifiers.has(index) || this.#isInFunctionType(index);
            const isName = (MODIFIERS.has(text) && !isModifier) || (SOFT_KEYWORDS.has(text) && !this.#isKeyword(index));
            if (isName || NAMES_LIKE_KEYWORDS.test(text)) {
                // Some other name of the same length
                this.#chars[token.start] = '_';
            }
        }
    }

    /** `$$"costs $5"`: only as many dollars as in front of the literal start a template. */
    #rewriteDollarStrings(): void {
        for (const { prefix, content } of this.#lexed.dollarStrings) {
            this.#blank(prefix.start, prefix.end);
            const dollars = '$'.repeat(prefix.end - prefix.start);
            for (let i = content.start; i < content.end; i++) {
                if (this.#source.startsWith(`${dollars}{`, i)) {
                    this.#fill(i, i + dollars.length - 1, '_');
                    i += dollars.length;
                } else if (this.#source[i] === '$') {
                    this.#chars[i] = '_';
                }
            }
        }
    }

    /**
     * Handles the annotations, modifiers, and context parameters starting at `index`. If a declaration follows, the modifiers
     * keep their meaning, and everything else is hidden from the grammar. Annotations of an expression are hidden as well.
     *
     * @returns Whether the token at `index` is hidden now.
     */
    #hidePrefix(index: number): boolean {
        const { annotations, annotationsEnd, contexts, modifiers, end } = this.#readPrefix(index);
        const first = this.#tokens[index];
        if (first === undefined || end === index) {
            return false;
        }
        const isAccessor = this.#isAccessor(end);
        const isDeclaration = isAccessor || this.#isDeclarationKeyword(end);
        if (this.#isBehindOperator(index)) {
            // The operator belongs to an unfinished expression only if a declaration follows for sure
            const isOnOneLine = this.#tokens.slice(index + 1, end + 1).every((token) => !token.startsLine);
            if (!first.startsLine || !isDeclaration || !isOnOneLine || modifiers.length < end - index) {
                return false;
            }
        }
        if (isDeclaration) {
            for (const modifier of modifiers) {
                this.#modifiers.add(modifier);
            }
        }
        if (this.#isInParentheses()) {
            // Annotations of parameters are no problem, and the header of their function shows them
            return false;
        }
        if (!isDeclaration) {
            // What looked like modifiers are names
            this.#prefixEnd = annotationsEnd;
            return this.#isAnnotatedExpression(index, annotationsEnd) && this.#hide(first, annotations, [], annotationsEnd);
        }
        this.#prefixEnd = end;
        const modifierTokens = modifiers.map((modifier) => this.#tokens[modifier]).filter((token) => token !== undefined);
        return isAccessor
            ? this.#hide(first, annotations, [...contexts, ...modifierTokens], end)
            : this.#hide(first, annotations, contexts, modifiers[0] ?? end);
    }

    #readPrefix(index: number): Prefix {
        const annotations: SourceAnnotation[] = [];
        const contexts: OffsetRange[] = [];
        const modifiers: number[] = [];
        let end = index;
        let annotationsEnd = index;
        for (let token = this.#tokens[end]; token !== undefined; token = this.#tokens[end]) {
            const open = this.#tokens[end + 1];
            const close = this.#tokens[open?.partner ?? -1];
            if (token.text === '@' && open?.start === token.end && open.text !== 'file') {
                const next = this.#afterAnnotation(end);
                const last = this.#tokens[next - 1] ?? token;
                annotations.push({ start: token.start, end: last.end, badges: this.#badgesOf(end, next) });
                annotationsEnd = modifiers.length + contexts.length === 0 ? next : annotationsEnd;
                end = next;
            } else if (MODIFIERS.has(token.text)) {
                modifiers.push(end++);
            } else if (token.text === 'context' && open?.text === '(' && open.partner !== undefined && close !== undefined) {
                contexts.push({ start: token.start, end: close.end });
                end = open.partner + 1;
            } else {
                break;
            }
        }
        return { annotations, annotationsEnd, contexts, modifiers, end };
    }

    /** Whether the annotations from `index` up to `end` belong to a statement or expression. */
    #isAnnotatedExpression(index: number, end: number): boolean {
        const target = this.#tokens[end];
        if (target === undefined || end === index || FILE_KEYWORDS.has(target.text)) {
            return false;
        }
        const isBody = target.text === '{' && [')', 'else'].includes(this.#text(index - 1) ?? '');
        return target.type === 'identifier' || target.text === '(' || isBody;
    }

    /**
     * Hides `annotations` and `modifiers`, and records them for the token at `visible`, the first one of the declaration
     * starting with `first` that the grammar gets to see.
     */
    #hide(first: Token, annotations: readonly SourceAnnotation[], modifiers: readonly OffsetRange[], visible: number): boolean {
        const start = this.#tokens[visible]?.start;
        if (start === undefined || annotations.length + modifiers.length === 0) {
            return false;
        }
        for (const range of [...annotations, ...modifiers]) {
            this.#blank(range.start, range.end);
        }
        const keywordStart = Math.min(start, ...modifiers.map((modifier) => modifier.start));
        this.prefixes.set(start, { start: first.start, keywordStart, annotations, modifiers });
        return this.#chars[first.start] === ' ';
    }

    /** Badges of the annotation, or the list of annotations, consisting of the tokens from `at` up to `end`. */
    #badgesOf(at: number, end: number): ExtractedAnnotation[] {
        const start = this.#text(at + 2) === ':' ? at + 3 : at + 1;
        const list = this.#text(start) === '[' ? start : undefined;
        const badges: ExtractedAnnotation[] = [];
        for (let i = list === undefined ? at : list + 1; i < end - (list === undefined ? 0 : 1); ) {
            const next = Math.max(list === undefined ? end : this.#afterAnnotationName(i), i + 1);
            const source = this.#source.slice(this.#tokens[i]?.start, this.#tokens[next - 1]?.end);
            // The last name in front of the arguments
            let name = list === undefined ? i + 1 : i;
            while (['.', ':'].includes(this.#text(name + 1) ?? '')) {
                name += 2;
            }
            const compact = `@${(this.#text(name) ?? '').replaceAll('`', '')}`;
            badges.push({ compact, full: `@${removePrefix(collapseWhitespace(source), '@')}` });
            i = next;
        }
        return badges;
    }

    /** Index of the first token behind the annotation starting at `at`. */
    #afterAnnotation(at: number): number {
        const start = this.#text(at + 2) === ':' ? at + 3 : at + 1;
        return this.#text(start) === '[' ? (this.#tokens[start]?.partner ?? start) + 1 : this.#afterAnnotationName(start);
    }

    /** Index of the first token behind the name at `index` and its arguments. */
    #afterAnnotationName(index: number): number {
        let i = index;
        while (this.#text(i + 1) === '.') {
            i += 2;
        }
        if (this.#text(i + 1) === '<') {
            i = this.#afterTypeParameters(i + 1) - 1;
        }
        const [name, next] = [this.#tokens[i], this.#tokens[i + 1]];
        return next?.text === '(' && next.start === name?.end && next.partner !== undefined ? next.partner + 1 : i + 1;
    }

    /**
     * Keeps a line starting with `token` from being taken for a continuation of the line before: `(...)` for arguments, and
     * the `is Type -> ...` of a `when` for a check of the previous result.
     */
    #startStatement(token: Token, index: number): void {
        const previous = this.#tokens[index - 1];
        const lineBreak = this.#chars.lastIndexOf('\n', token.start);
        if (previous === undefined || lineBreak < previous.end || this.#isInParentheses() || !this.#endsOperand(index - 1)) {
            return;
        }
        if (previous.text === ')' && CONTROL_KEYWORDS.has(this.#text((previous.partner ?? 0) - 1) ?? '')) {
            this.#joinLines(index);
        } else {
            this.#chars[lineBreak] = ';';
        }
    }

    #rewriteSquareBrackets(open: Token, index: number): void {
        const close = this.#tokens[open.partner ?? -1];
        const previous = this.#text(index - 1) ?? '';
        const next = this.#text((open.partner ?? index) + 1) ?? '';
        const isLoopVariable = previous === '(' && this.#text(index - 2) === 'for';
        const isInLambda = this.#text(this.#enclosing.at(-2) ?? -1) === '{';
        const isLambdaParameter = isInLambda && (previous === '{' || previous === ',') && ['->', ',', ':'].includes(next);
        if (close === undefined) {
            return;
        }
        if (previous === 'val' || previous === 'var' || isLoopVariable || isLambdaParameter) {
            // Destructuring by position: `val [name, age] = user`
            this.#chars[open.start] = '(';
            this.#chars[close.start] = ')';
        } else if (open.partner === index + 1 && BEFORE_NAMES.has(previous)) {
            // An empty array as a default value
            this.#chars[open.start] = '_';
            this.#blankToken(index + 1);
        }
    }

    /** Turns `(val name, val years = age) = user` into `val (name, years) = user`. */
    #rewriteNamedDestructuring(open: Token, index: number): void {
        const close = open.partner ?? index;
        if (this.#text(close + 1) !== '=' || this.#isBehindOperator(index)) {
            return;
        }
        const keyword = this.#tokens[index + 1]?.text ?? '';
        for (let i = index + 2; i < close; i++) {
            const isName = ['val', 'var'].includes(this.#text(i - 1) ?? '');
            if (!isName && this.#text(i) !== ',') {
                this.#blankToken(i);
            }
        }
        this.#chars.splice(open.start, keyword.length + 1, ...keyword, '(');
    }

    #rewriteSemicolon(token: Token, index: number): void {
        if (this.#text(index - 1) === ',') {
            // The trailing comma of enum entries
            this.#blankToken(index - 1);
        }
        let next = index + 1;
        while (MODIFIERS.has(this.#text(next) ?? '')) {
            next++;
        }
        if (this.#isAccessor(next)) {
            // `var x = 1; private set`
            this.#chars[token.start] = '\n';
        }
    }

    #rewriteControlHead(keyword: Token, index: number): void {
        const open = this.#tokens[index + 1];
        if (open?.text !== '(' || open.partner === undefined) {
            return;
        }
        const previous = this.#tokens[index - 1];
        const endsDoWhile = previous?.text === '}' && this.#text((previous.partner ?? 0) - 1) === 'do';
        const isLoop = keyword.text === 'for' || keyword.text === 'while';
        const isBranch = previous?.text === 'else' || (previous?.text === ')' && this.#text((previous.partner ?? 0) - 1) === 'if');
        if (isLoop && isBranch) {
            this.#wrapLoop(index);
        } else if (open.start === keyword.end && /^\s[ \t]$/.test(this.#source.slice(keyword.start - 2, keyword.start))) {
            // `for(...) { ... }` may be taken for a call, unless a space is moved behind the keyword
            this.#chars.splice(keyword.start - 1, keyword.text.length + 1, ...keyword.text, ' ');
        }
        if (keyword.text !== 'when' && !endsDoWhile) {
            // The body is expected on the same line
            this.#joinLines(open.partner + 1);
        }
    }

    /** Puts the loop in `if (condition) for (...) { ... }` into braces, without which it is taken for a call. */
    #wrapLoop(keyword: number): void {
        let last = keyword;
        while (CONTROL_KEYWORDS.has(this.#text(last) ?? '') && this.#text(last + 1) === '(') {
            last = (this.#tokens[last + 1]?.partner ?? last + 1) + 1;
        }
        for (let next = last; next < this.#tokens.length; next++) {
            const token = this.#tokens[next];
            const startsStatement = token?.startsLine === true && !this.#continues(next - 1, next);
            if (next > last && (startsStatement || ['}', ')', 'else'].includes(token?.text ?? ''))) {
                break;
            }
            last = token?.partner ?? next;
            next = last;
            if (token?.text === '{' || token?.text === ';') {
                break;
            }
        }
        const [start, end] = [this.#tokens[keyword]?.start ?? 0, this.#tokens[last]?.end ?? this.#source.length];
        if (this.#chars[start - 1] === ' ' && isBlank(this.#source.charAt(end))) {
            this.#chars[start - 1] = '{';
            this.#chars[end] = '}';
            if (isWhitespace(this.#source.charAt(end + 1))) {
                this.#chars[end + 1] = '\n';
            }
        }
    }

    /** `is Circle if radius > 0 ->`. */
    #blankGuard(arrow: number): void {
        const brace = this.#enclosing.at(-1) ?? -1;
        const head = this.#tokens[brace - 1];
        const keyword = head?.text === ')' && head.partner !== undefined ? head.partner - 1 : brace - 1;
        if (this.#text(brace) !== '{' || this.#text(keyword) !== 'when') {
            return;
        }
        for (let i = arrow - 1; i > brace; i--) {
            const token = this.#tokens[i];
            const isLineEnd = this.#tokens[i + 1]?.startsLine === true && !this.#continues(i, i + 1);
            if (token === undefined || isLineEnd || ['->', ';'].includes(token.text)) {
                return;
            }
            if (token.text === 'if') {
                if (!token.startsLine && i - 1 > brace && this.#text(i - 1) !== '->') {
                    this.#blank(token.start, this.#tokens[arrow]?.start ?? token.end);
                }
                return;
            }
            i = token.partner !== undefined && token.partner < i ? token.partner : i;
        }
    }

    /** `select<Unit> { ... }` and `listOf<Int>(1)` may be taken for two comparisons. */
    #hideTypeArguments(open: number): void {
        if (this.#tokens[open - 1]?.type !== 'identifier') {
            return;
        }
        let depth = 0;
        for (let i = open; i < this.#tokens.length; i++) {
            const token = this.#tokens[i];
            if (token === undefined || (token.type !== 'identifier' && !TYPE_TOKENS.has(token.text))) {
                return;
            }
            depth += token.text === '<' ? 1 : token.text === '>' ? -1 : 0;
            if (depth === 0) {
                const start = this.#tokens[open]?.start;
                const next = this.#tokens[i + 1];
                const isCall = next?.text === '{' || (next?.text === '(' && !next.startsLine);
                if (start !== undefined && (isCall || ['.', '?.', '::'].includes(next?.text ?? ''))) {
                    this.#fill(start, token.end, ' ');
                    this.hiddenArguments.set(start, token.end);
                }
                return;
            }
        }
    }

    /** `{ (key, value): Entry -> ... }`. */
    #hideDestructuredType(brace: number): void {
        const open = this.#tokens[brace + 1];
        const close = open?.text === '(' ? (open.partner ?? -1) : -1;
        if (this.#text(close + 1) !== ':') {
            return;
        }
        for (let i = close + 2; i < this.#tokens.length; i++) {
            const token = this.#tokens[i];
            if (token?.text === '->') {
                this.#blank(this.#tokens[close + 1]?.start ?? token.start, token.start);
            }
            if (token === undefined || token.text === '->' || (token.type !== 'identifier' && !TYPE_TOKENS.has(token.text))) {
                return;
            }
        }
    }

    /** Members need a line break in front of the closing brace, as in `object : Task { override fun run() { ... } }`. */
    #breakLineBefore(brace: number): void {
        const token = this.#tokens[brace];
        const open = token?.partner;
        const before = this.#source.slice(Math.max((token?.start ?? 0) - 2, 0), token?.start);
        if (token === undefined || open === undefined || token.startsLine || !/[ \t]$|[ \t]\}$/.test(before)) {
            return;
        }
        for (let i = open + 1; i < brace; i++) {
            const { text, partner } = this.#tokens[i] ?? {};
            if (text !== undefined && DECLARATION_KEYWORDS.has(text)) {
                if (before.endsWith('}')) {
                    this.#chars[token.start - 2] = '}';
                }
                this.#chars[token.start - 1] = '\n';
                return;
            }
            i = partner ?? i;
        }
    }

    /**
     * Hides what separates the name of a class from its `constructor`, and the delegate in `class A : B by b { ... }`, which is
     * taken for a call with a trailing lambda.
     */
    #rewriteTypeHeader(keyword: number): void {
        let i = this.#tokens[keyword + 1]?.type === 'identifier' ? keyword + 2 : keyword + 1;
        if (this.#text(i) === '<') {
            i = this.#afterTypeParameters(i);
        }
        const parameters = this.#text(i) === '(' ? i : this.#constructorBehind(i);
        if (parameters !== undefined) {
            const [name, last] = [this.#tokens[i - 1], this.#tokens[parameters]];
            this.#fill(name?.end ?? 0, last?.start ?? 0, ' ');
            i = this.#text(parameters) === '(' ? parameters : parameters + 1;
        }
        i = this.#text(i) === '(' ? (this.#tokens[i]?.partner ?? i) + 1 : i;
        let by: Token | undefined;
        if (this.#text(i) === ':') {
            for (; i < this.#tokens.length; i++) {
                const token = this.#tokens[i];
                const isTypeEnd = this.#text(i - 1) === '>' && !CONTINUES_PREVIOUS_LINE.has(token?.text ?? '');
                const isLineEnd = token?.startsLine === true && token.text !== '{' && (isTypeEnd || !this.#continues(i - 1, i));
                if (token === undefined || token.text === '{' || token.text === '}' || isLineEnd) {
                    break;
                }
                by = token.text === 'by' ? token : token.text === ',' ? undefined : by;
                i = token.partner ?? i;
            }
        }
        const brace = this.#tokens[i];
        if (brace?.text === '{') {
            this.typeBodies.add(i);
            this.#blank(by?.start ?? brace.start, brace.start);
        }
    }

    #afterTypeParameters(open: number): number {
        let depth = 0;
        for (let i = open; i < this.#tokens.length; i++) {
            const text = this.#text(i);
            depth += text === '<' ? 1 : text === '>' ? -1 : 0;
            if (depth === 0) {
                return i + 1;
            }
            if (text === '{' || text === '}') {
                break;
            }
        }
        return open;
    }

    /** Index of the `constructor` keyword if only modifiers and annotations lie between it and `start`. */
    #constructorBehind(start: number): number | undefined {
        for (let i = start; i < this.#tokens.length; ) {
            const text = this.#text(i) ?? '';
            if (text === 'constructor') {
                return i;
            }
            if (text !== '@' && !MODIFIERS.has(text)) {
                break;
            }
            i = text === '@' ? this.#afterAnnotation(i) : i + 1;
        }
        return undefined;
    }

    /** Hides the context parameters of a function type, as in `context(Scope) () -> Unit`. */
    #hideContextOfType(index: number): boolean {
        const [keyword, open] = [this.#tokens[index], this.#tokens[index + 1]];
        const close = this.#tokens[open?.text === '(' ? (open.partner ?? -1) : -1];
        const isType = [':', '(', ',', '<', '->', '='].includes(this.#text(index - 1) ?? '');
        if (keyword === undefined || close === undefined || !isType || this.#text((open?.partner ?? 0) + 1) !== '(') {
            return false;
        }
        this.#blank(keyword.start, close.end);
        return true;
    }

    /** Whether the token at `index` introduces a declaration. */
    #isDeclarationKeyword(index: number): boolean {
        const text = this.#text(index) ?? '';
        if (this.#isInParentheses() && PARAMETER_MODIFIERS.has(text)) {
            return true;
        }
        return DECLARATION_KEYWORDS.has(text) && (!SOFT_KEYWORDS.has(text) || this.#isKeyword(index));
    }

    /** Whether the soft keyword at `index` has its special meaning. */
    #isKeyword(index: number): boolean {
        const next = this.#text(index + 1);
        if (this.#isBehindOperator(index)) {
            return false;
        }
        switch (this.#text(index)) {
            case 'init':
                return next === '{';
            case 'constructor':
                return next === '(' || next === '{';
            case 'catch':
                return this.#text(index - 1) === '}' && next === '(';
            case 'finally':
                return this.#text(index - 1) === '}' && next === '{';
            case 'get':
            case 'set':
                return this.#isAccessor(index);
            case 'by':
            case 'where':
                return ![undefined, '.', '?.', ',', ')', '=', '}', '->', ':'].includes(next);
            default:
                return false;
        }
    }

    /** Whether the token at `index` is the `get` or `set` of a property, whose body may be missing as in `private set`. */
    #isAccessor(index: number): boolean {
        const [keyword, open] = [this.#text(index), this.#tokens[index + 1]];
        if (keyword !== 'get' && keyword !== 'set') {
            return false;
        }
        if (open?.text !== '(') {
            return open === undefined || open.startsLine || ['}', ';', ':'].includes(open.text);
        }
        const close = open.partner ?? -1;
        if (keyword === 'get') {
            return close === index + 2;
        }
        const name = this.#text(index + 2) === '@' ? this.#afterAnnotation(index + 2) : index + 2;
        const isParameter = this.#tokens[name]?.type === 'identifier' && (name + 1 === close || this.#text(name + 1) === ':');
        return isParameter && ['{', '=', ':'].includes(this.#text(close + 1) ?? '');
    }

    /** Whether the `suspend` at `index` is part of a type such as `suspend () -> Unit`. */
    #isInFunctionType(index: number): boolean {
        if (this.#text(index) !== 'suspend' || ['fun', '.'].includes(this.#text(index - 1) ?? '')) {
            return false;
        }
        const next = this.#tokens[index + 1];
        return next?.type === 'identifier' || (next?.text === '(' && this.#text((next.partner ?? index) + 1) === '->');
    }

    /** Whether the token at `index` must be a name, an operand, or a type according to what precedes it. */
    #isBehindOperator(index: number): boolean {
        const previous = this.#text(index - 1);
        const endsImport = previous === '*' && this.#text(index - 2) === '.';
        return previous !== undefined && BEFORE_NAMES.has(previous) && !endsImport;
    }

    /** Whether the operator at `index` is a prefix that can be hidden from the grammar. */
    #isPrefix(index: number): boolean {
        const [token, next] = [this.#tokens[index], this.#tokens[index + 1]];
        if (token === undefined || (token.text === '!' && next?.start === token.end && (next.text === 'in' || next.text === 'is'))) {
            return false;
        }
        if (this.#text(index - 1) === '(' && this.#text(index - 2) === '{') {
            // `{ (!a) || b }` must not look like `{ (a) -> b }`
            return false;
        }
        // Within parentheses, expressions go on in the next line
        const startsStatement = token.startsLine && !this.#isInParentheses();
        return token.text === '!' || startsStatement || !this.#endsOperand(index - 1);
    }

    /** Whether the token at `index` can be the last one of an operand. */
    #endsOperand(index: number): boolean {
        const token = this.#tokens[index];
        return (
            token !== undefined &&
            (token.type === 'string' ||
                (token.type === 'identifier' && !KEYWORDS_BEFORE_EXPRESSIONS.has(token.text)) ||
                /^(?:[)\]}'\d]|!!|\+\+|--)/.test(token.text))
        );
    }

    /** Whether the innermost brackets around the current token are not braces. */
    #isInParentheses(): boolean {
        return ['(', '['].includes(this.#text(this.#enclosing.at(-1) ?? -1) ?? '');
    }

    /** Whether a line ending with the token at `before` goes on with the one at `after`. */
    #continues(before: number, after: number): boolean {
        return CONTINUES_IN_NEXT_LINE.has(this.#text(before) ?? '') || CONTINUES_PREVIOUS_LINE.has(this.#text(after) ?? '');
    }

    /** Moves the token at `index` to the end of the previous line as far as the grammar is concerned. */
    #joinLines(index: number): void {
        const [previous, token] = [this.#tokens[index - 1], this.#tokens[index]];
        if (previous !== undefined && token?.startsLine === true) {
            this.#fill(previous.end, token.start, ' ');
        }
    }

    #text(index: number): string | undefined {
        return this.#tokens[index]?.text;
    }

    #blankToken(index: number): void {
        const token = this.#tokens[index];
        if (token !== undefined) {
            this.#blank(token.start, token.end);
        }
    }

    /** Replaces everything but line breaks by spaces. */
    #blank(start: number, end: number): void {
        for (let i = start; i < end; i++) {
            if (this.#source[i] !== '\n') {
                this.#chars[i] = ' ';
            }
        }
    }

    #fill(start: number, end: number, char: string): void {
        this.#chars.fill(char, start, end);
    }
}
