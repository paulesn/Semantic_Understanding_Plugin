import { docToPlainLines, docToPlainText } from '../../core/lang/docMarkup.ts';
import { removeSuffix, trim, trimEnd } from '../../core/text.ts';

/** Contents of a documentation comment. */
export interface DoxygenText {
    /** Free text; the first line serves as the summary. */
    readonly prose: readonly string[];
    /** Rendered commands such as `Parameter size: ...` and `Returns ...`. */
    readonly details: readonly string[];
}

const COMMAND = /^[@\\]([A-Za-z]+)(?:\[[^\]]*\])?[ \t-\r]*(.*)$/;
const ARGUMENT = /^([^ \t-\r]+)[ \t-\r]*(?:[-:][ \t-\r]+)?(.*)$/;

/** Commands whose text is part of the description. */
const PROSE_COMMANDS: ReadonlySet<string> = new Set(['brief', 'short', 'details']);

/** Commands with a named subject, e.g. a parameter. */
const SUBJECT_COMMANDS: ReadonlyMap<string, string> = new Map([
    ['param', 'Parameter '],
    ['tparam', 'Type parameter '],
    ['retval', 'Returns '],
    ['throw', 'Throws '],
    ['throws', 'Throws '],
    ['exception', 'Throws '],
]);

const LABELLED_COMMANDS: ReadonlyMap<string, string> = new Map([
    ['return', 'Returns '],
    ['returns', 'Returns '],
    ['result', 'Returns '],
    ['note', 'Note: '],
    ['warning', 'Warning: '],
    ['attention', 'Attention: '],
    ['remark', 'Remark: '],
    ['remarks', 'Remark: '],
    ['pre', 'Precondition: '],
    ['post', 'Postcondition: '],
    ['invariant', 'Invariant: '],
    ['see', 'See: '],
    ['sa', 'See: '],
    ['since', 'Since: '],
    ['deprecated', 'Deprecated: '],
    ['todo', 'Todo: '],
    ['bug', 'Bug: '],
]);

/** Commands that organize the generated documentation; their arguments mean nothing to a reader of the code. */
const STRUCTURAL_COMMANDS: ReadonlySet<string> = new Set([
    ...['file', 'class', 'struct', 'union', 'enum', 'fn', 'var', 'def', 'typedef', 'namespace', 'name', 'ingroup'],
    ...['defgroup', 'addtogroup', 'weakgroup', 'author', 'authors', 'date', 'version', 'copyright', 'internal'],
    ...['endinternal', 'cond', 'endcond', 'callgraph', 'callergraph', 'overload', 'nosubgrouping', 'par'],
    ...['headerfile', 'relates', 'relatesalso', 'memberof', 'private', 'protected', 'public'],
]);
const CODE_COMMANDS: ReadonlyMap<string, string> = new Map([
    ['code', 'endcode'],
    ['verbatim', 'endverbatim'],
]);

/**
 * Separates the comment `lines` into prose and details, interpreting Doxygen commands (`\param`, `@brief`, ...). A
 * command's text continues until a blank line or the next command. Code examples are left out, and inline markup is
 * replaced by plain text.
 */
export function interpretDoxygen(lines: readonly string[]): DoxygenText {
    const prose: string[] = [];
    const details: string[] = [];
    let isDetail = false;
    let codeEnd: string | undefined;

    for (const line of lines) {
        const [, command = '', rest = ''] = COMMAND.exec(line) ?? [];
        if (codeEnd !== undefined) {
            if (command === codeEnd) {
                codeEnd = undefined;
            }
            continue;
        }
        const subject = SUBJECT_COMMANDS.get(command);
        const label = LABELLED_COMMANDS.get(command);
        if (line === '' || STRUCTURAL_COMMANDS.has(command)) {
            isDetail = false;
        } else if (CODE_COMMANDS.has(command)) {
            codeEnd = CODE_COMMANDS.get(command);
            isDetail = false;
        } else if (PROSE_COMMANDS.has(command)) {
            isDetail = false;
            if (rest !== '') {
                prose.push(rest);
            }
        } else if (subject !== undefined) {
            isDetail = true;
            details.push(subject + subjectOf(rest));
        } else if (label !== undefined) {
            isDetail = true;
            details.push(label + docToPlainText(rest));
        } else if (isDetail) {
            details.push(`${trimEnd(details.pop() ?? '')} ${docToPlainText(line)}`);
        } else {
            prose.push(line);
        }
    }
    return { prose: docToPlainLines(prose), details: details.map((detail) => removeSuffix(trim(detail), ':')) };
}

/** `size: Number of bytes` for `size Number of bytes`. */
function subjectOf(text: string): string {
    const [, name, description] = ARGUMENT.exec(docToPlainText(text)) ?? [];
    if (name === undefined) {
        return text;
    }
    const subject = trimEnd(name, ':');
    return description === undefined || description === '' ? `${subject}:` : `${subject}: ${description}`;
}
