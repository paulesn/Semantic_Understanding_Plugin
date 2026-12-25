import type { LineRange } from '../../core/blocks/models.ts';
import { ColumnKind, type ScannedLine, scanLines } from '../../core/lang/commentScanner.ts';
import { extractCommentBody } from '../../core/lang/commentSyntax.ts';
import type { LanguageSupport } from '../../core/lang/languageSupport.ts';
import { collapseWhitespace, indentationOf, isBlank, trim, trimEnd } from '../../core/text.ts';

/** The parts of a `LanguageSupport` needed to tell statements apart. */
export type LanguageTraits = Pick<LanguageSupport, 'id' | 'commentSyntax'>;

/** A character of code and its position. */
export interface CodeCharacter {
    readonly line: number;
    readonly column: number;
    readonly char: string;
}

/** An opening bracket. */
export interface Bracket extends CodeCharacter {
    /** The bracket around this one. */
    readonly outer: Bracket | undefined;
    /** Number of brackets that are open behind this one, including itself. */
    readonly depth: number;
}

/** Conditional compilation: `#if`, its branches, and `#endif`. */
const CONDITIONAL = /^#[ \t]*(if|ifdef|ifndef|elif|elifdef|elifndef|else|endif)\b/;
const DIRECTIVE = /^#[ \t]*[a-z]+\b/;

/** Start of a line that continues the expression above it. Not "::name" in C++, "1..<n", or spread elements. */
export const LEADING_OPERATOR = /^(?:\.(?!\.\.)|\?|:(?!:)|,|=|&&|\|\||->|[-+*/%&|^<>] )/;

/** Wrapped part of the header of a declaration, but not a variable or function of that name. */
export const HEADER_CLAUSE = /^(?:where|extends|implements|permits|throws|requires)\b(?!\(|[ \t]*[=.:,;)])|^noexcept\b/;

/** End of a line whose expression continues on the next one. */
export const UNFINISHED = /(?:[=/%\\]|::|&&|\|\||(?<!\+)\+|(?<!-)-|[=-]>|\?[^;]*:|(?<![.\w$])(?:else|as|by|extends|implements|in|new|throw))$/;

/** Constructor in the header of a class. */
export const KOTLIN_CONSTRUCTOR = /^(?:@\w+(?:\(\))? )*(?:\w+ )*constructor ?\(/;

/** Languages in which a statement with a brace may follow one without a semicolon. */
const LINE_BASED: ReadonlySet<string> = new Set(['kotlin', 'tsjs']);

/** Languages with `do { ... } while (...)`. */
const DO_LOOPS: ReadonlySet<string> = new Set(['cpp', 'java', 'kotlin', 'tsjs']);

/** Call or definition of a Rust macro in front of its arguments. */
const MACRO = /\w!(?:[ \t]*\w+)?[ \t]*$/;

/** Beginning of the directives that keep a C++ header from being included twice. */
const INCLUDE_GUARD = /^#[ \t]*(?:ifndef|if[ \t]*!)/;

/** Lines among which a declaration has to get to its keyword. */
const HEAD_LINES = 4;

/** Only matters in files that mix tabs with spaces: as in GNU sources and in Python, a tab reaches to a multiple of this. */
const TAB_WIDTH = 8;

/**
 * What can be said about the lines of a file without parsing it: comments, brackets, and conditional compilation. This
 * works the same for all languages and does not depend on the code being complete.
 */
export class CodeLines {
    readonly lines: readonly string[];
    readonly language: LanguageTraits;
    readonly #scanned: readonly ScannedLine[];
    /** The lines without the white space around them. */
    readonly #texts: readonly string[];
    readonly #indents: readonly number[];
    /** Whether there is nothing but comments and white space on each line. */
    readonly #isWithoutCode: readonly boolean[];
    /** Innermost bracket open before each line, and at the end of the file. */
    readonly #brackets: (Bracket | undefined)[] = [undefined];
    /** Lowest number of open brackets within each line. */
    readonly #lowestDepths: number[] = [];
    /** Number of `#if` groups around each line, counting `#if` itself as outside and its other directives as inside. */
    readonly #groups: number[] = [0];
    /** For each line, the first one from there that is neither blank nor a comment. */
    readonly #nextCodeLines: readonly (number | undefined)[];
    /** Lines with the `while` of a `do` loop that began above. */
    readonly #loopEnds = new Set<number>();
    /** Lines of directives including those they are continued on with a backslash. */
    readonly #directives = new Set<number>();
    /** From the first to the last directive of the include guard, if there is one. */
    readonly #includeGuard: LineRange | undefined;

    constructor(lines: readonly string[], language: LanguageTraits) {
        this.lines = lines;
        this.language = language;
        this.#scanned = scanLines(lines, language.commentSyntax);
        this.#texts = lines.map(trim);
        this.#indents = lines.map(widthOfIndentation);
        this.#isWithoutCode = lines.map((_, line) => {
            const isInComment = this.#scanned[line]?.start === 'BLOCK_COMMENT' && isBlank(this.#scanned[line]?.code ?? '');
            return this.isBlank(line) || isInComment || this.isComment(line);
        });
        if (language.id === 'cpp') {
            this.#findDirectives();
        }
        this.#findBrackets();
        this.#nextCodeLines = lines.map((_, line) => line).reduceRight<(number | undefined)[]>((next, line) => {
            next[line] = this.hasNoCode(line) ? next[line + 1] : line;
            return next;
        }, []);
        if (DO_LOOPS.has(language.id)) {
            this.#findLoopEnds();
        }
        this.#includeGuard = this.#findIncludeGuard();
    }

    /** Text of `line` without the white space around it. */
    textOf(line: number): string {
        return this.#texts[line] ?? '';
    }

    /** Width of the white space `line` begins with. */
    indentOf(line: number): number {
        return this.#indents[line] ?? 0;
    }

    /** Column of the first character of `line` that is no white space. */
    #startOf(line: number): number {
        return indentationOf(this.lines[line] ?? '').length;
    }

    /** Whether `line` begins, or if `at` is `end`, ends in code instead of a string literal or comment. */
    isCodeAt(line: number, at: 'start' | 'end'): boolean {
        return this.#scanned[line]?.[at] === 'CODE';
    }

    /** Innermost bracket around the start of `line`. */
    bracketAround(line: number): Bracket | undefined {
        return this.#brackets[line];
    }

    /** Number of open brackets before `line`. */
    depthOf(line: number): number {
        return this.#brackets[line]?.depth ?? 0;
    }

    /** Lowest number of open brackets within `line`. */
    lowestDepthOf(line: number): number {
        return this.#lowestDepths[line] ?? 0;
    }

    /** Number of `#if` groups around `line`. */
    groupsAround(line: number): number {
        return this.#groups[line] ?? 0;
    }

    /** Whether all brackets and `#if` groups that are opened in the lines are closed there, and no others. */
    isBalanced({ start, end }: LineRange): boolean {
        const [depth, groups] = [this.depthOf(start), this.groupsAround(start)];
        for (let line = start; line <= end; line++) {
            const leavesGroup = this.groupsAround(line) <= groups && this.isConditional(line) && !this.opensGroup(line);
            if (this.lowestDepthOf(line) < depth || leavesGroup) {
                return false;
            }
        }
        return this.depthOf(end + 1) === depth && this.groupsAround(end + 1) === groups;
    }

    isBlank(line: number): boolean {
        return this.textOf(line) === '';
    }

    /** Whether `line` consists of nothing but a comment, which may continue on the next lines. */
    isComment(line: number): boolean {
        const scanned = this.#scanned[line];
        return (
            scanned?.start === 'CODE' &&
            isBlank(scanned.code) &&
            (scanned.commentColumn === this.#startOf(line) || this.textOf(line).startsWith('/*'))
        );
    }

    /** Text of the comment `line` consists of. */
    commentBody(line: number): string | undefined {
        return this.isComment(line) ? extractCommentBody(this.language.commentSyntax, this.textOf(line)) : undefined;
    }

    /** Whether `line` begins with code inside of a string literal, which is neither the literal's text nor the code around it. */
    isInterpolation(line: number): boolean {
        const { code = '', kinds } = this.#scanned[line] ?? {};
        const start = this.#startOf(line);
        return kinds?.[start] === ColumnKind.CODE && isBlank(code.charAt(start));
    }

    /** Whether `line` is part of the one above it because of a backslash there, which only C++ joins in comments, too. */
    isSpliced(line: number): boolean {
        const above = this.#scanned[line - 1];
        const isInComment = above?.commentColumn !== undefined && this.language.id !== 'cpp';
        return above?.end === 'CODE' && !isInComment && trimEnd(this.lines[line - 1] ?? '').endsWith('\\');
    }

    /** Whether `line` is a preprocessor directive or continues one. */
    isDirective(line: number): boolean {
        return this.#directives.has(line);
    }

    isConditional(line: number): boolean {
        return this.isDirective(line) && !this.isSpliced(line) && CONDITIONAL.test(this.textOf(line));
    }

    /** Whether `line` is an `#if` or a variant of it. */
    opensGroup(line: number): boolean {
        return this.isConditional(line) && /^#[ \t]*if/.test(this.textOf(line));
    }

    /** Whether `line` begins with the `while` of a `do` loop. */
    endsLoop(line: number): boolean {
        return this.#loopEnds.has(line);
    }

    /** Whether there is nothing but comments and white space on `line`. */
    hasNoCode(line: number): boolean {
        return this.#isWithoutCode[line] ?? true;
    }

    /** First line of code or preprocessor directive within the lines `from`..`to`. */
    firstCodeLine(from: number, to = this.lines.length - 1): number | undefined {
        const line = this.#nextCodeLines[from];
        return line !== undefined && line <= to ? line : undefined;
    }

    /** Last line of code or preprocessor directive up to `line`. */
    lastCodeLine(line: number): number | undefined {
        for (let above = line; above >= 0; above--) {
            if (!this.hasNoCode(above)) {
                return above;
            }
        }
        return undefined;
    }

    /** Whether `line` is among the arguments of a Rust macro, which can give its own meaning to anything in them. */
    isInMacro(line: number): boolean {
        for (let bracket = this.bracketAround(line); bracket !== undefined && this.language.id === 'rust'; bracket = bracket.outer) {
            if (MACRO.test(this.codeOf(bracket.line).slice(0, bracket.column))) {
                return true;
            }
        }
        return false;
    }

    /** Whether the gap in front of `line` is between the directives that keep a C++ header from being included twice. */
    isInIncludeGuard(line: number): boolean {
        const guard = this.#includeGuard;
        return guard !== undefined && line > guard.start + 1 && line <= guard.end;
    }

    /** Last character of code within the lines `from`..`to`, not counting comments and preprocessor directives. */
    lastCharacter(from: number, to: number): CodeCharacter | undefined {
        for (let line = to; line >= from; line--) {
            const code = this.hasNoCode(line) || this.isDirective(line) ? '' : this.codeOf(line);
            if (code !== '') {
                return { line, column: code.length - 1, char: code.slice(-1) };
            }
        }
        return undefined;
    }

    /** Code of `line` without comments and the contents of string literals, of which the closing quote is left. */
    codeOf(line: number): string {
        const { code = '', kinds = '' } = this.#scanned[line] ?? {};
        const text = this.lines[line] ?? '';
        const end = [...kinds].findLastIndex((kind, column) => kind !== ColumnKind.COMMENT && !isBlank(text.charAt(column)));
        return kinds[end] === ColumnKind.LITERAL ? code.slice(0, end) + text.charAt(end) : trimEnd(code.slice(0, end + 1));
    }

    /** Code of `line` and the next ones, to recognize a declaration even if its modifiers stand on lines of their own. */
    headOf(line: number): string {
        return trim(Array.from({ length: HEAD_LINES }, (_, index) => this.codeOf(line + index)).join('\n'));
    }

    /** The code closest above `line`, or an empty string if there is a blank line in between. */
    codeAbove(line: number): string {
        const above = this.previousCodeLine(line, true);
        return above === undefined ? '' : this.codeOf(above);
    }

    /** The code closest above `line`, whatever is in between. */
    codeBefore(line: number): string {
        const above = this.previousCodeLine(line);
        return above === undefined ? '' : this.codeOf(above);
    }

    /** The bracket closed by the last character of code on `line`, if it closes one. */
    bracketClosedBy(line: number): Bracket | undefined {
        const code = this.codeOf(line);
        let bracket = this.bracketAround(line);
        for (const { 0: char, index: column } of code.slice(0, -1).matchAll(/[()[\]{}]/g)) {
            bracket = '([{'.includes(char) ? { line, column, char, outer: bracket, depth: (bracket?.depth ?? 0) + 1 } : bracket?.outer;
        }
        return /[)\]}]$/.test(code) ? bracket : undefined;
    }

    /** Closest line of code above `line` that is no directive; with `stopsAtBlank`, there must be no blank line in between. */
    previousCodeLine(line: number, stopsAtBlank = false): number | undefined {
        for (let above = line - 1; above >= 0; above--) {
            if (this.isBlank(above) && stopsAtBlank) {
                return undefined;
            }
            if (!this.hasNoCode(above) && !this.isDirective(above)) {
                return above;
            }
        }
        return undefined;
    }

    /**
     * What stands in front of `bracket`, beginning with the character that ends the statement above it or opens the scope
     * it is in: `} else`, `( function()`, or `; class A extends B`. The contents of other brackets are left out.
     */
    headerOf(bracket: Bracket): string {
        let header = '';
        let nested = 0;
        for (let { line } = bracket; line >= 0; line--) {
            const code = this.isDirective(line) ? '' : (this.#scanned[line]?.code ?? '');
            const end = line === bracket.line ? bracket.column : code.length;
            if (isBlank(code.slice(0, end))) {
                continue;
            }
            for (let column = end - 1; column >= 0; column--) {
                const char = code.charAt(column);
                const [opens, closes] = ['([{'.includes(char), ')]}'.includes(char)];
                if (nested === 0) {
                    // Type arguments, JSX attributes, and the subject of a Rust "match" may end with a brace, too
                    const isInHeader = /^\s*>/.test(header) || (line === bracket.line && isBlank(header));
                    const endsStatement = char === ';' || (char === '}' && !isInHeader);
                    header = char + header;
                    if (opens || endsStatement) {
                        return normalize(header);
                    }
                }
                nested += Number(closes) - Number(opens);
                header = opens && nested === 0 ? char + header : header;
            }
            if (nested === 0 && LINE_BASED.has(this.language.id) && this.#beginsStatement(line, header)) {
                break;
            }
            header = nested === 0 ? ` ${header}` : header;
        }
        return normalize(header);
    }

    /** Line of the first semicolon that is directly in the scope `bracket` opens. */
    semicolonIn(bracket: Bracket): number | undefined {
        let nested = 0;
        for (let { line } = bracket; line < this.lines.length; line++) {
            const code = this.#scanned[line]?.code ?? '';
            for (const char of line === bracket.line ? code.slice(bracket.column + 1) : code) {
                nested += Number('([{'.includes(char)) - Number(')]}'.includes(char));
                if (nested < 0) {
                    return undefined;
                }
                if (char === ';' && nested === 0) {
                    return line;
                }
            }
        }
        return undefined;
    }

    /** Whether nothing above `line` belongs to `header`, which it begins with, in a language without semicolons. */
    #beginsStatement(line: number, header: string): boolean {
        const above = trim(this.codeAbove(line));
        const text = trim(header);
        const isContinued = LEADING_OPERATOR.test(text) || HEADER_CLAUSE.test(text) || text.startsWith('>');
        const isExpected = /[,:<]$|^@[\w.:]+(?:\(.*\))?$/.test(above) || UNFINISHED.test(above);
        const isConstructor = this.language.id === 'kotlin' && KOTLIN_CONSTRUCTOR.test(text) && !/^$|[{}]$/.test(above);
        return !isContinued && !isExpected && !isConstructor;
    }

    #findDirectives(): void {
        for (const line of this.lines.keys()) {
            const isStart = this.isCodeAt(line, 'start') && DIRECTIVE.test(this.textOf(line));
            if (this.isSpliced(line) ? this.isDirective(line - 1) : isStart) {
                this.#directives.add(line);
            }
        }
    }

    #findIncludeGuard(): LineRange | undefined {
        const start = this.firstCodeLine(0);
        const end = this.lastCodeLine(this.lines.length - 1);
        if (start === undefined || end === undefined || !this.opensGroup(start) || !INCLUDE_GUARD.test(this.textOf(start))) {
            return undefined;
        }
        const isDefined = this.firstCodeLine(start + 1) === start + 1 && this.isDirective(start + 1);
        const isAround = this.groupsAround(end + 1) === 0 && this.#groups.slice(start + 1, end + 1).every((groups) => groups > 0);
        return isDefined && isAround ? { start, end } : undefined;
    }

    #findBrackets(): void {
        /** Brackets before each open `#if` and at the end of its first branch. */
        const groups: { readonly before: Bracket | undefined; after?: { readonly bracket: Bracket | undefined } }[] = [];
        let bracket: Bracket | undefined;
        for (const [line, { code }] of this.#scanned.entries()) {
            let lowest = bracket?.depth ?? 0;
            for (const { 0: char, index: column } of this.isDirective(line) ? [] : code.matchAll(/[()[\]{}]/g)) {
                if ('([{'.includes(char)) {
                    bracket = { line, column, char, outer: bracket, depth: (bracket?.depth ?? 0) + 1 };
                } else {
                    lowest = Math.min(lowest, (bracket?.depth ?? 0) - 1);
                    bracket = bracket?.outer;
                }
            }
            const group = groups.at(-1);
            if (this.opensGroup(line)) {
                groups.push({ before: bracket });
            } else if (this.isConditional(line) && group !== undefined) {
                // Several branches may open the same bracket, so only the first one counts
                group.after ??= { bracket };
                const isEnd = /endif\b/.test(this.textOf(line));
                bracket = isEnd ? group.after.bracket : group.before;
                groups.length -= Number(isEnd);
            }
            this.#lowestDepths.push(lowest);
            this.#brackets.push(bracket);
            this.#groups.push(groups.length);
        }
    }

    #findLoopEnds(): void {
        /** Number of open brackets around each `do` whose `while` has not been found yet. */
        const loops: number[] = [];
        let depth = 0;
        let previous = '';
        for (const [line, { code }] of this.#scanned.entries()) {
            for (const { 0: token, index: column } of code.matchAll(/\w+|[^\s\w]/g)) {
                depth += Number('([{'.includes(token)) - Number(')]}'.includes(token));
                if (token === 'do' && previous !== '.') {
                    loops.push(depth);
                } else if (token === 'while' && previous !== 'do') {
                    while ((loops.at(-1) ?? 0) > depth) {
                        loops.pop();
                    }
                    if (loops.at(-1) === depth) {
                        loops.pop();
                        if (isBlank(code.slice(0, column))) {
                            this.#loopEnds.add(line);
                        }
                    }
                }
                previous = token;
            }
        }
    }
}

function widthOfIndentation(line: string): number {
    return [...indentationOf(line)].reduce((width, char) => (char === '\t' ? width - (width % TAB_WIDTH) + TAB_WIDTH : width + 1), 0);
}

function normalize(header: string): string {
    return trim(collapseWhitespace(header)).replace(/ (?=\()/g, '');
}
