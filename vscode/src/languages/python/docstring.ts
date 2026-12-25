import { isDecorative } from '../../core/lang/blockDocComments.ts';
import {
    collapseWhitespace,
    ellipsized,
    indentationOf,
    isBlank,
    isWhitespace,
    removeSuffix,
    substringAfter,
    substringAfterLast,
    substringBefore,
    trim,
    trimEnd,
} from '../../core/text.ts';

/** A docstring split into what the card shows and what its hover popup lists. */
export interface PythonDocstring {
    /** Non-blank lines above the first section, summary first. */
    readonly prose: readonly string[];
    /** One entry per documented parameter, attribute, result, and exception, e.g. `Parameter path (str): File to read.` */
    readonly facts: readonly string[];
}

type FactPrefix = 'Parameter' | 'Attribute' | 'Returns' | 'Yields' | 'Raises';

/** Known section titles and the prefix of the facts they list; `undefined` for sections without facts. */
const SECTION_PREFIXES: ReadonlyMap<string, FactPrefix | undefined> = new Map<string, FactPrefix | undefined>([
    ...entriesFor('Parameter', 'args', 'arguments', 'params', 'parameters', 'other parameters', 'keyword args', 'keyword arguments'),
    ...entriesFor('Attribute', 'attributes'),
    ...entriesFor('Returns', 'return', 'returns'),
    ...entriesFor('Yields', 'yield', 'yields'),
    ...entriesFor('Raises', 'raise', 'raises'),
    ...entriesFor(
        undefined,
        'attention', 'caution', 'danger', 'error', 'example', 'examples', 'hint', 'important', 'methods', 'note', 'notes',
        'receives', 'references', 'see also', 'tip', 'todo', 'warning', 'warnings', 'warns',
    ),
]);

/** reStructuredText field names and the prefix of the facts they contribute to. */
const FIELD_PREFIXES: ReadonlyMap<string, FactPrefix> = new Map<string, FactPrefix>([
    ...entriesFor('Parameter', 'param', 'parameter', 'arg', 'argument', 'key', 'keyword', 'kwarg', 'type'),
    ...entriesFor('Attribute', 'ivar', 'cvar', 'var', 'vartype'),
    ...entriesFor('Returns', 'return', 'returns', 'rtype'),
    ...entriesFor('Yields', 'yield', 'yields'),
    ...entriesFor('Raises', 'raise', 'raises', 'except', 'exception'),
]);
const TYPE_FIELDS: ReadonlySet<string> = new Set(['type', 'vartype', 'rtype']);

/** Scientific docstrings explain parameters over many paragraphs; the popup only needs the gist. */
const MAX_FACT_LENGTH = 160;

const BULLET = /^[-*•][ \t-\r]+/;
const OPENING = /^([A-Za-z]*)("{3}|'{3}|["'])/;
const ESCAPE = /\\([\n"'\\])/g;
const UNDERLINE = /^[-=]{3,}$/;
const FIELD = /^:(\w+)(?:[ \t-\r]+([^:]+))?:(.*)$/;

/**
 * Parses the source text of a string `literal`, including its prefix and quotes, in plain, Google, NumPy, or
 * reStructuredText (Sphinx) style.
 *
 * Styles are not configured or guessed upfront: whatever section is recognized ends the prose.
 */
export function parseDocstring(literal: string): PythonDocstring {
    const [opening, prefix = '', quotes = ''] = OPENING.exec(literal) ?? [];
    if (opening === undefined) {
        return { prose: [], facts: [] };
    }
    const content = removeSuffix(literal.slice(opening.length), quotes);
    return new SectionReader(dedent(/r/i.test(prefix) ? content : unescape(content))).read();
}

function entriesFor<T extends FactPrefix | undefined>(prefix: T, ...names: readonly string[]): (readonly [string, T])[] {
    return names.map((name) => [name, prefix] as const);
}

/**
 * Resolves the escapes needed to write quotes, backslashes, and wrapped lines; escapes for other characters read better as
 * they were typed.
 */
function unescape(content: string): string {
    return content.replace(ESCAPE, (_match, char: string) => (char === '\n' ? '' : char));
}

interface Line {
    readonly indent: number;
    readonly text: string;
}

/** The first line starts right behind the quotes, so only the other lines tell the indentation (PEP 257). */
function dedent(content: string): Line[] {
    const lines = content.split('\n');
    const indents = lines.map((line) => indentationOf(line).length);
    const margin = lines.reduce((least, line, index) => (index === 0 || isBlank(line) ? least : Math.min(least, indents[index] ?? 0)), Infinity);
    return lines.map((line, index) => ({ indent: index === 0 ? 0 : Math.max((indents[index] ?? 0) - margin, 0), text: trim(line) }));
}

interface Fact {
    readonly prefix: FactPrefix;
    readonly name: string;
    type: string;
    text: string;
}

function renderFact({ prefix, name, type, text }: Fact): string | undefined {
    const subject = name === '' ? type : type === '' ? name : `${name} (${type})`;
    if (subject === '' && text === '') {
        return undefined;
    }
    const contents = subject === '' ? text : text === '' ? subject : `${subject}: ${text}`;
    return ellipsized(collapseWhitespace(`${prefix} ${contents}`), MAX_FACT_LENGTH);
}

class SectionReader {
    readonly #lines: readonly Line[];
    readonly #prose: string[] = [];
    readonly #facts: Fact[] = [];
    #index = 0;

    constructor(lines: readonly Line[]) {
        this.#lines = lines;
    }

    read(): PythonDocstring {
        let inProse = true;
        for (let line = this.#lines[this.#index]; line !== undefined; line = this.#lines[this.#index]) {
            const isAtStart = inProse && this.#prose.length === 0;
            if (line.text === '' || isDecorative(line.text)) {
                this.#index++;
            } else if (isAtStart && this.#isUnderlined(this.#index) && !SECTION_PREFIXES.has(line.text.toLowerCase())) {
                this.#prose.push(line.text);
                this.#index += 2;
            } else if (this.#readSection(line)) {
                inProse = false;
            } else {
                if (inProse) {
                    this.#prose.push(line.text);
                }
                this.#index++;
            }
        }
        return { prose: this.#prose, facts: this.#facts.map(renderFact).filter((fact) => fact !== undefined) };
    }

    /** Consumes the section starting with `line`, which is the current one, if any. */
    #readSection(line: Line): boolean {
        const field = matchField(line);
        if (field !== undefined) {
            this.#readField(line, field);
        } else if (this.#isUnderlined(this.#index)) {
            this.#readNumpySection(line);
        } else if (this.#isGoogleHeader(line)) {
            this.#readGoogleSection(line);
        } else {
            return false;
        }
        return true;
    }

    #isUnderlined(index: number): boolean {
        return this.#lines[index]?.text !== '' && UNDERLINE.test(this.#lines[index + 1]?.text ?? '');
    }

    /** `Args:` on a line of its own, followed by an indented body. */
    #isGoogleHeader(line: Line): boolean {
        if (!line.text.endsWith(':') || !SECTION_PREFIXES.has(googleTitle(line))) {
            return false;
        }
        let body = this.#index + 1;
        while (this.#lines[body]?.text === '') {
            body++;
        }
        return (this.#lines[body]?.indent ?? 0) > line.indent;
    }

    #readField(line: Line, { name, argument, text }: Field): void {
        const body = joinText([text, ...this.#takeIndented(line.indent)]);
        const prefix = FIELD_PREFIXES.get(name);
        if (prefix === undefined) {
            return;
        }
        // "param int x": the type may precede the name
        const subject = substringAfterLast(argument, ' ').replaceAll('\\', '');
        if (TYPE_FIELDS.has(name)) {
            this.#factFor(prefix, subject, 'type').type = body;
            return;
        }
        const fact = this.#factFor(prefix, subject, 'text');
        fact.text = body;
        fact.type = argument.slice(0, Math.max(argument.lastIndexOf(' '), 0)) || fact.type;
    }

    /** Types and descriptions arrive as separate fields in any order; finds the fact still missing `property`. */
    #factFor(prefix: FactPrefix, name: string, property: 'type' | 'text'): Fact {
        const incomplete = this.#facts.find((fact) => fact.prefix === prefix && fact.name === name && fact[property] === '');
        return incomplete ?? this.#addFact({ prefix, name, type: '', text: '' });
    }

    #addFact(fact: Fact): Fact {
        this.#facts.push(fact);
        return fact;
    }

    /**
     * ```
     * Args:
     *     path (str): File to read,
     *         relative to the root.
     * ```
     */
    #readGoogleSection(header: Line): void {
        const prefix = SECTION_PREFIXES.get(googleTitle(header));
        const body = this.#takeIndented(header.indent);
        const [first] = body;
        if (prefix === undefined || first === undefined) {
            return;
        }
        if (prefix === 'Returns' || prefix === 'Yields') {
            this.#addFact({ prefix, name: '', type: '', text: joinText(body) });
            return;
        }
        for (const entry of entriesOf(body, first.indent)) {
            this.#addFact({ prefix, name: '', type: '', text: joinText(entry).replace(BULLET, '') });
        }
    }

    /**
     * ```
     * Parameters
     * ----------
     * path : str
     *     File to read.
     * ```
     */
    #readNumpySection(header: Line): void {
        const prefix = SECTION_PREFIXES.get(header.text.toLowerCase());
        this.#index += 2;
        const body: Line[] = [];
        for (let line = this.#lines[this.#index]; line !== undefined; line = this.#lines[++this.#index]) {
            if (this.#isUnderlined(this.#index) || matchField(line) !== undefined) {
                break;
            }
            if (line.text !== '') {
                body.push(line);
            }
        }
        if (prefix === undefined) {
            return;
        }
        for (const [subject, ...text] of entriesOf(body, header.indent)) {
            if (subject !== undefined) {
                const name = trim(substringBefore(subject.text, ':'));
                this.#addFact({ prefix, name, type: trim(substringAfter(subject.text, ':', '')), text: joinText(text) });
            }
        }
    }

    /** Consumes the current line and the non-blank lines following it that are indented deeper than `indent`. */
    #takeIndented(indent: number): Line[] {
        const body: Line[] = [];
        for (let line = this.#lines[++this.#index]; line !== undefined; line = this.#lines[++this.#index]) {
            if (line.text !== '') {
                if (line.indent <= indent) {
                    break;
                }
                body.push(line);
            }
        }
        return body;
    }
}

function googleTitle(line: Line): string {
    return trimEnd(removeSuffix(line.text, ':')).toLowerCase();
}

/** A reStructuredText field such as `:param x: ...`, with its name in lower case. */
interface Field {
    readonly name: string;
    readonly argument: string;
    readonly text: Line;
}

/** Recognizes `:param x: ...`, as opposed to prose starting with a role such as ``:class:`Foo` ``. */
function matchField(line: Line): Field | undefined {
    const match = FIELD.exec(line.text);
    if (match === null) {
        return undefined;
    }
    const [, name = '', argument = '', text = ''] = match;
    if (!FIELD_PREFIXES.has(name.toLowerCase()) && text !== '' && !isWhitespace(text)) {
        return undefined;
    }
    return { name: name.toLowerCase(), argument: trim(argument), text: { indent: line.indent, text: trim(text) } };
}

/** Splits `body` into entries, each starting with a line indented by at most `entryIndent`. */
function entriesOf(body: readonly Line[], entryIndent: number): Line[][] {
    const entries: Line[][] = [];
    for (const line of body) {
        const current = entries.at(-1);
        if (current === undefined || line.indent <= entryIndent) {
            entries.push([line]);
        } else {
            current.push(line);
        }
    }
    return entries;
}

function joinText(lines: readonly Line[]): string {
    return lines
        .map((line) => line.text)
        .filter((text) => text !== '')
        .join(' ');
}
