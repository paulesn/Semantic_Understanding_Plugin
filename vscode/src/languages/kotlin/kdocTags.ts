import { contentOfDocComment } from '../../core/lang/blockDocComments.ts';
import { JVM_STYLE } from '../../core/lang/commentSyntax.ts';
import { docToPlainText } from '../../core/lang/docMarkup.ts';
import { trim } from '../../core/text.ts';

const TAG = /^@(\w+)[ \t-\r]*(.*)$/;
const SUBJECT = /^\[?([^ \t-\r\]]+)\]?[ \t-\r]*(.*)$/s;

/**
 * Returns one hover fact per `@param`, `@property`, `@return`, and `@throws`/`@exception` tag of `kdoc` (the full source of
 * the comment), in source order. Text continued on the following lines belongs to the tag; other tags are skipped, and so
 * is the prose above the tags, which becomes the description instead.
 */
export function kdocFacts(kdoc: string): string[] {
    const tags: { readonly name: string; body: string }[] = [];
    for (const content of contentOfDocComment(kdoc.split('\n'), JVM_STYLE)) {
        const [, name, text = ''] = TAG.exec(content) ?? [];
        const current = tags.at(-1);
        if (name !== undefined) {
            tags.push({ name, body: text });
        } else if (current !== undefined && content !== '') {
            current.body += ` ${content}`;
        }
    }
    return tags.map(({ name, body }) => factOf(name, docToPlainText(trim(body)))).filter((fact) => fact !== undefined);
}

function factOf(tag: string, body: string): string | undefined {
    switch (tag) {
        case 'param':
            return subjectFact('Parameter', body);
        case 'property':
            return subjectFact('Property', body);
        case 'throws':
        case 'exception':
            return subjectFact('Throws', body);
        case 'return':
            return body === '' ? undefined : `Returns ${body}`;
        default:
            return undefined;
    }
}

function subjectFact(prefix: string, body: string): string | undefined {
    const [, subject, text] = SUBJECT.exec(body) ?? [];
    if (subject === undefined) {
        return undefined;
    }
    return text === undefined || text === '' ? `${prefix} ${subject}` : `${prefix} ${subject}: ${text}`;
}
