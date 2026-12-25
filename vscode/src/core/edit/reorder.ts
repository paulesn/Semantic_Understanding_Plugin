import { containsLine, type LineRange } from '../blocks/models.ts';
import { type ScannedLine, scanLines } from '../lang/commentScanner.ts';
import type { CommentSyntax } from '../lang/commentSyntax.ts';
import { indentationOf, isBlank, trim, trimEnd } from '../text.ts';

/** Where a block is moved to. */
export interface DropTarget {
    /** 0-based line the block is inserted before; the number of lines stands for the end of the file. */
    readonly insertLine: number;
    /**
     * Start line of the block it is placed next to and thus becomes a sibling of. When omitted, the indentation is
     * inferred from the code around `insertLine`.
     */
    readonly scopeLine?: number;
    /**
     * Set by callers that move a block within its scope and know that a statement ends above `insertLine`: the
     * indentation stays the same whatever the code around the gap looks like.
     */
    readonly keepsIndentation?: boolean;
}

/** A move expressed as removing whole lines in one place and inserting them in another. */
export interface BlockMovePlan {
    /** Lines of the block, together with the blank lines next to it that separate it from its neighbour and go along. */
    readonly removed: LineRange;
    /** Original line the `inserted` lines are placed before; the number of lines stands for the end of the file. */
    readonly insertLine: number;
    /** Lines of the block with their new indentation, and the blank lines separating it from its new neighbour. */
    readonly inserted: readonly string[];
    /** Lines of the block afterwards. */
    readonly moved: LineRange;
}

const DEFAULT_INDENT_STEP = '    ';

/** Lines ending a scope, or a section of it such as a `case` label or a C++ access specifier. */
const CLOSING_LINE =
    /^(?:[})\]]|<\/|\/>|end[ \t-\r]*(?:[;,)\]}]|$)|(?:case\b.*|default|public|protected|private)[ \t-\r]*:[ \t-\r]*\{?$)/;

/** Label of a branch, which does not end the scope of other branches. */
const CASE_LABEL = /^(?:case|default)\b/;

/** Preprocessor directives are conventionally not indented along with the code around them. */
const PREPROCESSOR_LINE = /^#[ \t-\r]*(?:if|ifdef|ifndef|elif|else|endif|define|undef|include|pragma|error)\b/;

const OPENING_DIRECTIVE = /^#[ \t-\r]*(?:if|ifdef|ifndef|elif|else)\b/;
const CLOSING_DIRECTIVE = /^#[ \t-\r]*(?:elif|else|endif)\b/;

/** Python clauses continuing the statement above them: nothing can be inserted in between. */
const CONTINUATION_CLAUSE = /^(?:elif\b|else[ \t-\r]*:|except\b|finally[ \t-\r]*:)/;

/** Label of a branch in a Python `match`. */
const PYTHON_CASE = /^case\b.*:/;

const DOCSTRING_START = /^[rRuU]?(?:"{3}|'{3})/;

/**
 * Plans moving the lines `source` to `target`, adjusting their indentation to the scope there. The blank lines separating
 * the block from what is next to it go along, and those at the beginning or end of a scope stay there. Returns `undefined`
 * if the move changes nothing, is out of bounds, or would tear a literal or statement apart.
 *
 * @param syntax Tells code from string contents, and indentation-based languages from others.
 */
export function planMove(
    lines: readonly string[],
    source: LineRange,
    target: DropTarget,
    syntax: CommentSyntax,
): BlockMovePlan | undefined {
    if (source.start < 0 || source.end < source.start || source.end >= lines.length) {
        return undefined;
    }
    const insertLine = Math.min(Math.max(target.insertLine, 0), lines.length);
    if (insertLine >= source.start && insertLine <= source.end + 1) {
        return undefined;
    }
    const gap = new DropGap(lines, insertLine, source, syntax);
    if (gap.splitsLiteral || (target.scopeLine !== undefined && gap.splitsStatement)) {
        return undefined;
    }

    const range = [source.start, source.end + 1] as const;
    const [block, scannedBlock] = [lines.slice(...range), gap.scanned.slice(...range)];
    const oldIndent = indentationOfCode(block, scannedBlock);
    const scopeIndent = target.scopeLine === undefined ? gap.inferIndentation() : indentationOf(lines[target.scopeLine] ?? '');
    const newIndent = target.keepsIndentation === true ? oldIndent : (scopeIndent ?? oldIndent);
    const moved = reindent(block, scannedBlock, newIndent);

    const isDownwards = insertLine > source.end;
    const [above, below] = [gap.neighbourAbove(source.start, oldIndent), gap.neighbourBelow(source.end + 1, oldIndent)];
    const [near, far] = isDownwards ? [below, above] : [above, below];
    const separating = near.isEdge && !far.isEdge ? far : near;
    const isAlone = near.isEdge && far.isEdge;

    const next = gap.neighbourBelow(insertLine, newIndent);
    // The line break at the end of the file stays there
    const line = next.line === undefined ? insertLine - gap.neighbourAbove(insertLine, newIndent).distance : insertLine;
    const previous = gap.neighbourAbove(line, newIndent);
    const existing = previous.isEdge || next.isEdge || target.keepsIndentation === true ? 0 : previous.distance + next.distance;
    const count = (separating.distance > 0 || isAlone) && existing > 0 ? existing : separating.distance;
    const blank = Array.from({ length: count }, () => '');
    const [fitsAbove, fitsBelow] = [previous, next].map((neighbour) => !neighbour.isEdge && neighbour.distance === 0);
    const isAbove = fitsAbove === true && (isDownwards || fitsBelow !== true);
    const inserted = [...(isAbove ? blank : []), ...moved, ...(!isAbove && fitsBelow === true ? blank : [])];

    const removed = {
        start: source.start - (separating === above ? above.distance : 0),
        end: source.end + (separating === below ? below.distance : 0),
    };
    const start = line + (isAbove ? blank.length : 0) - (isDownwards ? removed.end - removed.start + 1 : 0);
    return { removed, insertLine: line, inserted, moved: { start, end: start + moved.length - 1 } };
}

/**
 * Infers one level of indentation from lines following an opened scope, so that blocks moved in a file indented by two
 * spaces or tabs stay consistent with it.
 */
export function inferIndentStep(lines: readonly string[]): string | undefined {
    const occurrences = new Map<string, number>();
    const code = lines.filter((line) => !isBlank(line));
    for (const [index, opener] of code.entries()) {
        const openerIndent = indentationOf(opener);
        const innerIndent = indentationOf(code[index + 1] ?? '');
        if (/[{:([]$/.test(trimEnd(opener)) && innerIndent.length > openerIndent.length && innerIndent.startsWith(openerIndent)) {
            const step = innerIndent.slice(openerIndent.length);
            occurrences.set(step, (occurrences.get(step) ?? 0) + 1);
        }
    }
    const most = Math.max(...occurrences.values());
    return [...occurrences.keys()].find((step) => occurrences.get(step) === most);
}

/**
 * Infers the indentation of the block `source` when it is moved before the line `insertLine`, or returns `undefined`
 * when there is no code to align with.
 */
export function inferTargetIndentation(
    lines: readonly string[],
    insertLine: number,
    source: LineRange,
    syntax: CommentSyntax,
): string | undefined {
    return new DropGap(lines, insertLine, source, syntax).inferIndentation();
}

/** The closest line above or below a block that is not blank. */
interface Neighbour {
    /** `undefined` at the beginning or end of the file. */
    readonly line: number | undefined;
    /** Number of blank lines in between. */
    readonly distance: number;
    /** Whether the scope begins or ends there, so that blank lines in between do not separate anything. */
    readonly isEdge: boolean;
}

/** The gap between two lines of code a block is dropped into, looking past the moved lines themselves. */
class DropGap {
    readonly scanned: readonly ScannedLine[];
    /** Whether the gap lies inside of a multi-line string or comment. */
    readonly splitsLiteral: boolean;
    /** Whether the gap lies between a Python statement and its `else`, `except`, ... clause. */
    readonly splitsStatement: boolean;
    readonly #lines: readonly string[];
    readonly #targetLine: number;
    readonly #source: LineRange;
    readonly #isIndentationBased: boolean;
    /** Number of open brackets before each line. */
    readonly #openBrackets: number[] = [0];
    /** Closest lines of code around the gap. */
    readonly #next: number | undefined;
    readonly #previous: number | undefined;

    constructor(lines: readonly string[], targetLine: number, source: LineRange, syntax: CommentSyntax) {
        this.scanned = scanLines(lines, syntax);
        this.#lines = lines;
        this.#targetLine = targetLine;
        this.#source = source;
        this.#isIndentationBased = syntax.indentationBased;
        for (const { code } of this.scanned) {
            const [opened, closed] = [code.match(/[([{]/g), code.match(/[)\]}]/g)].map((brackets) => brackets?.length ?? 0);
            this.#openBrackets.push((this.#openBrackets.at(-1) ?? 0) + (opened ?? 0) - (closed ?? 0));
        }
        const aligned = lines.flatMap((_, line) => (this.#isAligned(line) ? [line] : []));
        this.#next = aligned.find((line) => line >= targetLine);
        this.#previous = aligned.findLast((line) => line < targetLine);
        this.splitsLiteral = targetLine < lines.length && this.scanned[targetLine]?.start !== 'CODE';
        this.splitsStatement = this.#isIndentationBased && CONTINUATION_CLAUSE.test(this.#trimmed(this.#next));
    }

    /** Indentation of a block dropped into the gap, or `undefined` when there is no code to align with. */
    inferIndentation(): string | undefined {
        return this.#isIndentationBased ? this.#inferForIndentedSuites() : this.#inferForDelimitedScopes();
    }

    /** What is above the gap in front of `line`, seen from a block with the indentation `indent` there. */
    neighbourAbove(line: number, indent: string): Neighbour {
        const closest = this.#lines.slice(0, line).findLastIndex((text) => !isBlank(text));
        // Between brackets, code can be indented untidily
        const isStatement = !this.#isIndentationBased && /[;,)\]}]$/.test(this.#codeOf(closest));
        const opensScope = this.#opensScope(closest) || this.#isDirective(closest, OPENING_DIRECTIVE);
        const isEdge = closest < 0 || opensScope || (!isStatement && this.#isOutside(closest, indent));
        return { line: closest < 0 ? undefined : closest, distance: line - 1 - closest, isEdge };
    }

    /** What is below the gap in front of `line`, seen from a block with the indentation `indent` there. */
    neighbourBelow(line: number, indent: string): Neighbour {
        const closest = this.#lines.findIndex((text, index) => index >= line && !isBlank(text));
        const endsScope = this.#endsScope(closest) || this.#isDirective(closest, CLOSING_DIRECTIVE);
        const isEdge = closest < 0 || endsScope || (this.#isIndentationBased && this.#isOutside(closest, indent));
        return { line: closest < 0 ? undefined : closest, distance: (closest < 0 ? this.#lines.length : closest) - line, isEdge };
    }

    #isDirective(line: number, pattern: RegExp): boolean {
        return !this.#isIndentationBased && pattern.test(this.#trimmed(line));
    }

    #isOutside(line: number, indent: string): boolean {
        return this.scanned[line]?.start === 'CODE' && this.#indentOf(line).length < indent.length;
    }

    #opensScope(line: number): boolean {
        return /(?:[{([:]|->|=>)$/.test(this.#codeOf(line));
    }

    /** Whether the scope or section of the block ends in front of `line`. */
    #endsScope(line: number): boolean {
        const text = this.#trimmed(line);
        if (this.#isIndentationBased) {
            return CONTINUATION_CLAUSE.test(text);
        }
        return CLOSING_LINE.test(text) && !(CASE_LABEL.test(text) && CASE_LABEL.test(this.#trimmed(this.#source.start)));
    }

    /** Whether `line` tells something about the indentation of its surroundings. */
    #isAligned(line: number): boolean {
        const trimmed = this.#trimmed(line);
        return (
            !containsLine(this.#source, line) &&
            trimmed !== '' &&
            this.scanned[line]?.start === 'CODE' &&
            (this.#isIndentationBased || !PREPROCESSOR_LINE.test(trimmed))
        );
    }

    #trimmed(line: number | undefined): string {
        return trim(line === undefined ? '' : (this.#lines[line] ?? ''));
    }

    #indentOf(line: number | undefined): string {
        return indentationOf(line === undefined ? '' : (this.#lines[line] ?? ''));
    }

    #codeOf(line: number): string {
        return trimEnd(this.scanned[line]?.code ?? '');
    }

    /** Without closing braces, several scopes may end at the gap, and the block could belong to any of them. */
    #inferForIndentedSuites(): string | undefined {
        const nextIndent = this.#indentOf(this.#next);
        if (this.#previous === undefined) {
            return this.#next === undefined ? undefined : nextIndent;
        }
        // Comments can be indented at will
        const nextStatement = this.#lines.findIndex((_, line) => line >= this.#targetLine && this.#isAligned(line) && !this.#isComment(line));
        const statementIndent = this.#indentOf(nextStatement);
        if (this.#codeOf(this.#previous).endsWith(':')) {
            const headerIndent = this.#indentOf(this.#startOfStatement(this.#previous));
            return statementIndent.length > headerIndent.length ? statementIndent : headerIndent + this.#indentStep();
        }
        const levels = this.#enclosingIndents(this.#previous);
        const isComment = this.#next !== undefined && this.#isComment(this.#next);
        const isOdd = isComment && (!levels.includes(nextIndent) || nextIndent.length < statementIndent.length);
        // Dropped right onto a line: become its sibling
        if (this.#next === this.#targetLine && !this.splitsStatement && !isOdd) {
            return nextIndent;
        }
        const lowest = (isOdd ? statementIndent : nextIndent).length;
        const open = levels.filter(({ length }) => (this.splitsStatement ? length > lowest : length >= lowest));
        // A comment above the gap can end the suites it is indented less than
        const previousIndent = this.#indentOf(this.#previous);
        const highest = this.#isComment(this.#previous) && levels.includes(previousIndent) ? previousIndent.length : Infinity;
        const closed = open.filter(({ length }) => length <= highest);
        const possible = closed.length > 0 ? closed : open;
        // Prefer the block's own level so that it neither sinks into nor escapes the scope above the gap
        const ownIndent = this.#indentOf(this.#source.start);
        return possible.find((indent) => indent.length <= ownIndent.length) ?? possible.at(-1) ?? nextIndent;
    }

    /**
     * Indentations of `line` and all scopes around it, deepest first. Only branches can be next to the branches of a
     * `match`.
     */
    #enclosingIndents(line: number): string[] {
        const isCase = PYTHON_CASE.test(this.#trimmed(this.#source.start));
        const indents: string[] = [];
        for (let end = line; end >= 0; ) {
            const start = this.#startOfStatement(end);
            const indent = this.#indentOf(start);
            const isInner = indent.length < (indents.at(-1)?.length ?? Infinity);
            const isOtherScope = !isCase && PYTHON_CASE.test(this.#trimmed(start));
            if (isInner && this.#isAligned(start) && !this.#isComment(start) && !isOtherScope) {
                indents.push(indent);
            }
            end = start - 1;
        }
        return indents;
    }

    /** First line of the statement ending on `line`, which may be wrapped in brackets or by a backslash. */
    #startOfStatement(line: number): number {
        for (let start = line; start > 0; start--) {
            const isWrapped = (this.#openBrackets[start] ?? 0) > 0 || trimEnd(this.#lines[start - 1] ?? '').endsWith('\\');
            if (!isWrapped && this.scanned[start]?.start === 'CODE') {
                return start;
            }
        }
        return 0;
    }

    #isComment(line: number): boolean {
        return this.#codeOf(line) === '' && this.scanned[line]?.commentColumn !== undefined;
    }

    #inferForDelimitedScopes(): string | undefined {
        const nextIndent = this.#indentOf(this.#next);
        const closesScope = this.#next !== undefined && CLOSING_LINE.test(this.#trimmed(this.#next));
        if (this.#next !== undefined && !closesScope) {
            return nextIndent;
        }
        if (this.#previous === undefined) {
            return undefined;
        }
        const previousIndent = this.#indentOf(this.#previous);
        if (this.#opensScope(this.#previous)) {
            return previousIndent + this.#indentStep();
        }
        if (!closesScope) {
            return previousIndent;
        }
        // The line above may be a wrapped expression or, in JSX, the opening tag itself
        const innerIndent = nextIndent + this.#indentStep();
        const isEmptyElement = previousIndent === nextIndent && this.#trimmed(this.#next).startsWith('</');
        return previousIndent.length > innerIndent.length || isEmptyElement ? innerIndent : previousIndent;
    }

    #indentStep(): string {
        return inferIndentStep(this.#lines) ?? (this.#indentOf(this.#previous).includes('\t') ? '\t' : DEFAULT_INDENT_STEP);
    }
}

/** The smallest indentation of the code in a block. */
function indentationOfCode(blockLines: readonly string[], scanned: readonly ScannedLine[]): string {
    const visible = [...blockLines.entries()].filter(([index, line]) => !isBlank(line) && scanned[index]?.start !== 'STRING');
    // Commented-out code and directives often begin in the first column, wherever they are
    const code = visible.filter(([index, line]) => !isBlank(scanned[index]?.code ?? '') && !PREPROCESSOR_LINE.test(trim(line)));
    const indents = (code.length > 0 ? code : visible).map(([, line]) => indentationOf(line));
    return (indents[0] ?? '').slice(0, Math.min(...indents.map(({ length }) => length)));
}

/**
 * Re-indents the lines of a block so that the smallest indentation of its code becomes `targetIndent`, keeping the
 * relative indentation and leaving blank lines empty. The contents of multi-line strings are left alone because their
 * white space is data, except for docstrings.
 */
function reindent(blockLines: readonly string[], scanned: readonly ScannedLine[], targetIndent: string): readonly string[] {
    const indent = indentationOfCode(blockLines, scanned);
    if (indent === targetIndent) {
        return blockLines;
    }
    const isStringContent = findStringContent(blockLines, scanned);
    return blockLines.map((line, index) => {
        if (isStringContent[index] === true) {
            return line;
        }
        const isOutside = indentationOf(line).length < indent.length;
        return isBlank(line) ? '' : isOutside ? line : targetIndent + line.slice(indent.length);
    });
}

/** Marks the lines that begin inside of a multi-line string other than a docstring. */
function findStringContent(blockLines: readonly string[], scanned: readonly ScannedLine[]): boolean[] {
    let isDocstring = false;
    return blockLines.map((_, index) => {
        if (scanned[index]?.start !== 'STRING') {
            return false;
        }
        const opener = index - 1;
        if (opener >= 0 && scanned[opener]?.start !== 'STRING') {
            const codeAbove = scanned.slice(0, opener).findLast((line) => !isBlank(line.code))?.code ?? '';
            isDocstring = DOCSTRING_START.test(trim(blockLines[opener] ?? '')) && trimEnd(codeAbove).endsWith(':');
        }
        return !isDocstring;
    });
}
