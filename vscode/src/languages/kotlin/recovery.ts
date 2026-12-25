import type { OffsetRange } from '../../core/lang/languageSupport.ts';
import { isBlank } from '../../core/text.ts';
import type { GrammarText } from './grammarText.ts';
import type { Token } from './lexer.ts';

/** What a file or the code between two braces consists of. */
type BodyKind = 'FILE' | 'MEMBERS' | 'STATEMENTS' | 'WHEN_ENTRIES';

/** Tokens from `start` up to `end`, which lie directly within a body. */
interface Section {
    readonly start: number;
    readonly end: number;
    readonly kind: BodyKind;
}

/** Code around a part of a body that makes it a file of its own. */
const SURROUNDINGS: Readonly<Record<BodyKind, readonly [string, string]>> = {
    FILE: ['', ''],
    // With a member in front, a lone name is no enum entry
    MEMBERS: ['class A {\nval x = 1\n', '\n}'],
    STATEMENTS: ['fun f() {\n', '\n}'],
    WHEN_ENTRIES: ['fun f() {\nwhen (x) {\n', '\n}\n}'],
};

/** Words and operators at the start of a line that belong to the statement before. */
const CONTINUATIONS: ReadonlySet<string> = new Set([
    'else', 'catch', 'finally', 'by', 'where', 'as', '.', '?.', '?:', '&&', '||', ')', ']', '}', ':', ',', '{', '->', '=',
]);

/** Operators at the end of a line that continue in the next one if that is indented. */
const OPEN_ENDS: ReadonlySet<string> = new Set([
    '=', '+=', '-=', '&&', '||', '==', '!=', '<', '<=', '>=', '+', '-', '*', '/', '%', '?:', '.', '?.', '..', '(', '[', ',', ':', '->',
    'in', 'is', 'as', 'else', 'by',
]);

/** Tokens other than names that may occur among the parameters of a lambda. */
const PARAMETER_TOKENS: ReadonlySet<string> = new Set(['(', ')', ',', ':', '.', '?', '<', '>', '*']);

/** Splitting up a file takes one more pass for each level of nesting. */
const MAX_DEPTH = 30;

/** Longest statement of which single lines are hidden. */
const MAX_SEARCHED_LINES = 100;

/** Limits the time spent on files with errors all over the place. */
const MAX_CHECKS = 1000;

/**
 * Hides the statements that the grammar cannot parse. While a statement is being typed, the grammar tends to give up on
 * everything around it, although the brackets still tell which code belongs together.
 *
 * @param isValid Whether the grammar understands a file.
 */
export function hideBrokenStatements(grammarText: GrammarText, isValid: (text: string) => boolean): string {
    return new Recovery(grammarText, isValid).run();
}

class Recovery {
    readonly #tokens: readonly Token[];
    readonly #typeBodies: ReadonlySet<number>;
    readonly #isValid: (text: string) => boolean;
    #text: string;
    #checkCount = 0;

    constructor(grammarText: GrammarText, isValid: (text: string) => boolean) {
        this.#tokens = grammarText.tokens;
        this.#typeBodies = grammarText.typeBodies;
        this.#text = grammarText.text;
        this.#isValid = isValid;
    }

    run(): string {
        let sections: Section[] = [{ start: 0, end: this.#tokens.length, kind: 'FILE' }];
        for (let depth = 0; depth < MAX_DEPTH && sections.length > 0; depth++) {
            sections = sections.flatMap((section) => this.#repair(section));
        }
        return this.#text;
    }

    /** Hides the broken statements of `section` and returns the bodies that contain further ones. */
    #repair(section: Section): Section[] {
        const [before, after] = SURROUNDINGS[section.kind];
        const isValid = (code: string): boolean => ++this.#checkCount > MAX_CHECKS || this.#isValid(before + code + after);
        const broken: Section[] = [];
        for (const { start, end } of this.#statementsOf(section)) {
            const [first, last] = [this.#tokens[start], this.#tokens[end - 1]];
            if (first === undefined || last === undefined || isValid(this.#text.slice(first.start, last.end))) {
                continue;
            }
            const bodies = this.#bodiesWithin(start, end);
            const head = bodies.reduce((code, body) => {
                const from = (this.#tokens[body.start - 1]?.end ?? 0) - first.start;
                const to = (this.#tokens[body.end]?.start ?? 0) - first.start;
                return code.slice(0, from) + blank(code.slice(from, to)) + code.slice(to);
            }, this.#text.slice(first.start, last.end));
            const brokenLine = isValid(head) ? undefined : findBrokenLine(head, isValid);
            if (brokenLine !== undefined) {
                this.#hide(first.start + brokenLine.start, first.start + brokenLine.end);
            }
            if (bodies.length > 0 && (brokenLine !== undefined || isValid(head))) {
                broken.push(...bodies);
            } else if (bodies.length === 0 && brokenLine === undefined) {
                this.#hide(first.start, last.end);
            } else if (bodies.length > 0 && bodies.every((body) => body.kind === 'STATEMENTS')) {
                // The statements within are more useful without what they belong to than not at all
                let position = first.start;
                for (const body of bodies) {
                    this.#hide(position, this.#tokens[body.start - 1]?.end ?? position);
                    position = this.#tokens[body.end]?.start ?? position;
                }
                this.#hide(position, last.end);
                broken.push(...bodies);
            }
        }
        return broken;
    }

    /** Splits `section` into its statements, members, or entries. */
    #statementsOf(section: Section): { readonly start: number; readonly end: number }[] {
        const statements: { start: number; end: number }[] = [];
        for (let i = section.start; i < section.end; i++) {
            const token = this.#tokens[i];
            const current = statements.at(-1);
            if (token === undefined) {
                break;
            }
            if (current === undefined || (i > section.start && this.#startsStatement(i, current.start))) {
                statements.push({ start: i, end: i + 1 });
            }
            i = token.partner !== undefined && token.partner > i && token.partner < section.end ? token.partner : i;
            const extended = statements.at(-1);
            if (extended !== undefined) {
                extended.end = i + 1;
            }
        }
        return statements;
    }

    #startsStatement(index: number, statementStart: number): boolean {
        const [previous, token, first] = [this.#tokens[index - 1], this.#tokens[index], this.#tokens[statementStart]];
        if (previous === undefined || token === undefined || first === undefined || previous.text === ';') {
            return true;
        }
        if (!token.startsLine || CONTINUATIONS.has(token.text) || this.#isAccessor(index)) {
            return false;
        }
        // An expression is only taken for one of several lines if it looks like one
        return !(OPEN_ENDS.has(previous.text) && this.#columnOf(token) > this.#columnOf(first));
    }

    #isAccessor(index: number): boolean {
        const token = this.#tokens[index];
        const next = this.#tokens[index + 1];
        const isKeyword = token?.text === 'get' || token?.text === 'set';
        return isKeyword ? next?.text === '(' || next?.startsLine !== false : next?.startsLine === false && next.text === 'set';
    }

    /** The bodies enclosed by the outermost braces between the tokens `start` and `end`. */
    #bodiesWithin(start: number, end: number): Section[] {
        const bodies: Section[] = [];
        for (let i = start; i < end; i++) {
            const { text, partner } = this.#tokens[i] ?? {};
            if (text === '{' && partner !== undefined && partner < end && this.#tokens[i - 1]?.type !== 'string') {
                bodies.push({ start: this.#afterParameters(i, partner), end: partner, kind: this.#kindOf(i) });
                i = partner;
            }
        }
        return bodies;
    }

    #kindOf(brace: number): BodyKind {
        if (this.#typeBodies.has(brace)) {
            return 'MEMBERS';
        }
        const previous = this.#tokens[brace - 1];
        const keyword = previous?.text === ')' && previous.partner !== undefined ? previous.partner - 1 : brace - 1;
        return this.#tokens[keyword]?.text === 'when' ? 'WHEN_ENTRIES' : 'STATEMENTS';
    }

    /** Index of the first token behind `{` or, for a lambda with parameters, `{ a, b ->`. */
    #afterParameters(brace: number, end: number): number {
        if (this.#kindOf(brace) !== 'STATEMENTS') {
            return brace + 1;
        }
        for (let i = brace + 1; i < end; i++) {
            const token = this.#tokens[i];
            if (token?.text === '->') {
                return i + 1;
            }
            if (token === undefined || (token.type !== 'identifier' && !PARAMETER_TOKENS.has(token.text))) {
                break;
            }
        }
        return brace + 1;
    }

    #columnOf(token: Token): number {
        return token.start - (this.#text.lastIndexOf('\n', token.start - 1) + 1);
    }

    #hide(start: number, end: number): void {
        this.#text = this.#text.slice(0, start) + blank(this.#text.slice(start, end)) + this.#text.slice(end);
    }
}

/** Finds the one line of `code` without which it is valid. */
function findBrokenLine(code: string, isValid: (code: string) => boolean): OffsetRange | undefined {
    const lines = code.split('\n');
    const lineCount = lines.filter((line) => !isBlank(line)).length;
    if (lineCount < 2 || lineCount > MAX_SEARCHED_LINES) {
        return undefined;
    }
    let start = 0;
    for (const line of lines) {
        const end = start + line.length;
        // Without its braces, a body would not be one any more
        if (!isBlank(line) && !/[{}]/.test(line) && isValid(code.slice(0, start) + blank(line) + code.slice(end))) {
            return { start, end };
        }
        start = end + 1;
    }
    return undefined;
}

/** Replaces everything but line breaks by spaces. */
function blank(text: string): string {
    return text.replace(/[^\n]/g, ' ');
}
