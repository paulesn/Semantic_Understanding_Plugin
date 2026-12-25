import type { LineRange } from '../../core/blocks/models.ts';
import { contentOfDocComment, extractLeadingComments, findDocCommentStart } from '../../core/lang/blockDocComments.ts';
import { docToPlainText } from '../../core/lang/docMarkup.ts';
import { isDirectiveForCodeBelow } from '../../core/lang/toolDirectives.ts';
import { trim, trimEnd, trimStart } from '../../core/text.ts';

const TAG = /^@(\w+)[ \t-\r]*(.*)$/;
const NAME = /^(?:\[[ \t-\r]*([^ \t-\r=\]]+)[^\]]*\]+|([^ \t-\r]+))[ \t-\r]*(.*)$/;
const LEADING_DASH = /^[-–—][ \t-\r]*/;

/**
 * Finds the JSDoc comment of a declaration whose first token is on `startLine` and whose keyword or name is on
 * `keywordLine`: directly above it (`//` comments and directives may be in between), or between its decorators.
 */
export function findJsDoc(lines: readonly string[], startLine: number, keywordLine: number): LineRange | undefined {
    const lineAt = (line: number): string => lines[line] ?? '';
    let last = startLine - 1;
    while (last >= 0 && (trimStart(lineAt(last)).startsWith('//') || isDirectiveForCodeBelow(lineAt(last)))) {
        last--;
    }
    if (last >= 0 && trimEnd(lineAt(last)).endsWith('*/')) {
        const first = findDocCommentStart(lines, last);
        if (first !== undefined && trimStart(lineAt(first)).startsWith('/**')) {
            return { start: first, end: last };
        }
    }
    let start = startLine;
    while (start <= keywordLine && !trimStart(lineAt(start)).startsWith('/**')) {
        start++;
    }
    for (let end = start; end <= keywordLine; end++) {
        if (lineAt(end).includes('*/')) {
            return { start, end };
        }
    }
    return undefined;
}

/** Whether the JSDoc comment in `docLines` says anything besides its tags. */
export function hasProse(docLines: readonly string[]): boolean {
    return extractLeadingComments(docLines, 0, docLines.length - 1).lines.length > 0;
}

/**
 * Returns one fact per `@param`, `@returns`, and `@throws` tag (and their synonyms) in `docLines`, in source order. A
 * `{type}` is only mentioned when there is no text. Text continued on the following lines belongs to the tag; other tags
 * are skipped.
 */
export function jsDocFacts(docLines: readonly string[]): string[] {
    const tags: { readonly name: string; body: string }[] = [];
    for (const content of contentOfDocComment(docLines)) {
        const [, name, body = ''] = TAG.exec(content) ?? [];
        const last = tags.at(-1);
        if (name !== undefined) {
            tags.push({ name, body });
        } else if (content !== '' && last !== undefined) {
            last.body += ` ${content}`;
        }
    }
    return tags.map(({ name, body }) => factOf(name, trim(body))).filter((fact) => fact !== undefined);
}

function factOf(tag: string, body: string): string | undefined {
    const { type, rest } = splitType(body);
    switch (tag) {
        case 'param':
        case 'arg':
        case 'argument': {
            const [, optionalName, name = '', text = ''] = NAME.exec(rest) ?? [];
            const subject = optionalName ?? name;
            return subject === '' ? undefined : factAbout(`Parameter ${subject}`, plainText(text) || type);
        }
        case 'returns':
        case 'return': {
            const text = plainText(rest) || type;
            return text === '' ? undefined : `Returns ${text}`;
        }
        case 'throws':
        case 'exception':
            if (type !== '') {
                return factAbout(`Throws ${type}`, plainText(rest));
            }
            return rest === '' ? undefined : `Throws ${docToPlainText(rest)}`;
        default:
            return undefined;
    }
}

function factAbout(subject: string, text: string): string {
    return text === '' ? subject : `${subject}: ${text}`;
}

function plainText(text: string): string {
    return docToPlainText(text.replace(LEADING_DASH, ''));
}

/** Splits `{Promise<{ id: string }>} the user` into the type between the balanced braces and the text after it. */
function splitType(body: string): { readonly type: string; readonly rest: string } {
    // `{@link X}` at the beginning is prose, not a type
    if (body.startsWith('{') && !body.startsWith('{@')) {
        let depth = 0;
        for (let index = 0; index < body.length; index++) {
            const char = body.charAt(index);
            if (char === '{') {
                depth++;
            } else if (char === '}' && --depth === 0) {
                return { type: trim(body.slice(1, index)), rest: trim(body.slice(index + 1)) };
            }
        }
    }
    return { type: '', rest: body };
}
