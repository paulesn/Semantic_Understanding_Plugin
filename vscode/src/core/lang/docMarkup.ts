import { removePrefix, trim } from '../text.ts';

/** `{@code List<String>}` with up to one level of braces inside, or a Markdown code span on one line. */
const VERBATIM = /\{@(?:code|literal)[ \t-\r]([^{}]*(?:\{[^{}]*\}[^{}]*)*)\}|(?<!`)(`+)[^`\n]+\2/g;

/** Stands for the verbatim text with the given index while the text around it is processed. */
const PLACEHOLDER = /\uE000(\d+)\uE001/g;

const LINK = /\{@link(?:plain|code)?[ \t-\r]([^{}]*)\}/g;

/** Target of a link, whose parameter list may contain spaces, and its label: `Foo#bar(int, int) label`. */
const LINK_CONTENT = /^([^ \t-\r|(]+(?:\([^)]*\))?)[ \t-\r]*\|?[ \t-\r]*(.*)$/s;

/** `{@return the size}`, which Javadoc turns into a sentence. What was in braces inside of it has been replaced already. */
const RETURN = /\{@return[ \t-\r]([^{}]*)\}/g;

/** Doxygen commands formatting the following word: `\p size`, `@c nullptr`. */
const WORD_COMMAND = /(^|[ \t-\r(])[@\\](?:p|c|a|e|em|b|ref)[ \t-\r]+/g;

const LINE_BREAK = /(?:(?<![ \t])[ \t]+)?<\/?(?:p|br)(?:[ \t-\r][^<>]*)?\/?>[ \t]*/gi;
const FORMATTING_TAG = /<(\/?)(b|i|u|em|strong|code|tt|kbd|var|samp|sub|sup|a|pre|ul|ol|li)(?:[ \t-\r][^<>]*)?>/gi;
const ENTITY = /&(lt|gt|amp);/g;
const ENTITIES: Readonly<Record<string, string>> = { lt: '<', gt: '>', amp: '&' };

/**
 * Replaces the inline markup in the consecutive `lines` of a doc comment (Javadoc, KDoc, JSDoc, Doxygen), dropping lines
 * that are blank afterwards.
 */
export function docToPlainLines(lines: readonly string[]): string[] {
    return docToPlainText(lines.join('\n'))
        .split(/\r\n|\n|\r/)
        .map(trim)
        .filter((line) => line !== '');
}

/**
 * Replaces the inline markup in `text`, which may have several lines, by the plain text shown on cards.
 *
 * Only what is certainly markup is replaced: generic types such as `List<String>`, unpaired tags, Markdown, and KDoc's
 * `[links]` stay as they are, and so does everything inside of backticks.
 */
export function docToPlainText(text: string): string {
    if (!/[{<&@\\]/.test(text)) {
        return text;
    }
    // Code is set aside because it may look like markup
    const verbatim: string[] = [];
    const marked = text.replace(VERBATIM, (match: string, code: string | undefined) => {
        verbatim.push(code === undefined ? match : trim(code));
        return `\uE000${verbatim.length - 1}\uE001`;
    });
    const plain = withoutPairedTags(
        marked
            .replace(LINK, (_match, content: string) => linkText(trim(content)))
            .replace(RETURN, (_match, value: string) => `Returns ${trim(value)}`)
            .replace(WORD_COMMAND, '$1')
            .replace(LINE_BREAK, ' '),
    ).replace(ENTITY, (match, name: string) => ENTITIES[name] ?? match);
    return trim(plain.replace(PLACEHOLDER, (match, index: string) => verbatim[Number(index)] ?? match));
}

/** The label of a link if it has one, otherwise `Foo.bar` for the target `Foo#bar`. */
function linkText(content: string): string {
    const [, target, label] = LINK_CONTENT.exec(content) ?? [];
    if (target === undefined) {
        return content;
    }
    if (label !== undefined && label !== '') {
        return label;
    }
    return target.includes('://') ? target : removePrefix(target, '#').replaceAll('#', '.');
}

/** Removes the formatting tags that are closed, which `List<A>` in front of a link is not. */
function withoutPairedTags(text: string): string {
    const open = new Map<string, number[]>();
    const paired = new Set<number>();
    for (const { 1: slash, 2: name = '', index } of text.matchAll(FORMATTING_TAG)) {
        const sameName = open.get(name.toLowerCase()) ?? [];
        open.set(name.toLowerCase(), sameName);
        if (slash === '') {
            sameName.push(index);
            continue;
        }
        const opening = sameName.pop();
        if (opening !== undefined) {
            paired.add(opening).add(index);
        }
    }
    return text.replace(FORMATTING_TAG, (tag, _slash, _name, index: number) => (paired.has(index) ? '' : tag));
}
