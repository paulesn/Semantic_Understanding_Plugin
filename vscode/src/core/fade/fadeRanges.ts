import { containsLine, lineCountOf, type LineRange, type SemanticBlock, type SemanticBlockKind } from '../blocks/models.ts';
import { type CommentSyntax, extractCommentBody } from '../lang/commentSyntax.ts';
import type { OffsetRange } from '../lang/languageSupport.ts';
import type { SourceText } from '../source.ts';
import { isIdentifierPart, trim } from '../text.ts';
import { LexicalMap } from './lexicalMap.ts';
import { isReservedWord } from './reservedWords.ts';

const DECLARATION_KINDS: ReadonlySet<SemanticBlockKind> = new Set(['FUNCTION', 'TYPE', 'IMPL']);

/**
 * One version of a file, prepared for finding the code related to a symbol or block. Create it once per version: the
 * cursor moves far more often than the text changes.
 */
export class FadeSource {
    readonly source: SourceText;
    /** All comment-delimited and structural blocks of the file. */
    readonly blocks: readonly SemanticBlock[];
    readonly languageId: string;
    readonly #syntax: CommentSyntax;
    #lexicalMap: LexicalMap | undefined;

    /** @param languageId Id of the `LanguageSupport`, used to tell keywords from identifiers. */
    constructor(source: SourceText, blocks: readonly SemanticBlock[], syntax: CommentSyntax, languageId: string) {
        this.source = source;
        this.blocks = blocks;
        this.languageId = languageId;
        this.#syntax = syntax;
    }

    /** Tells code from comments and strings. */
    get lexicalMap(): LexicalMap {
        this.#lexicalMap ??= new LexicalMap(this.source.text, this.#syntax);
        return this.#lexicalMap;
    }

    /** Whether `line` holds nothing but a comment. */
    isCommentOnly(line: number): boolean {
        const text = this.source.line(line);
        const trimmed = trim(text);
        if (trimmed === '') {
            return false;
        }
        const firstCharacter = this.source.offsetAt(line, text.indexOf(trimmed));
        return this.lexicalMap.roleAt(firstCharacter) === 'COMMENT' || extractCommentBody(this.#syntax, trimmed) !== undefined;
    }
}

/**
 * Returns the identifier touching `offset` (a cursor right behind the last letter still counts), or `undefined` for white
 * space, operators, numbers, keywords, and any word inside of a comment.
 */
export function identifierAt(file: FadeSource, offset: number): OffsetRange | undefined {
    const { text } = file.source;
    const word = wordAt(text, offset);
    if (word === undefined) {
        return undefined;
    }
    const role = file.lexicalMap.roleAt(word.start);
    // The `$` of a Kotlin string template `"$name"` introduces the identifier without belonging to it
    const isTemplate = role === 'STRING' && text[word.start] === '$' && word.end - word.start > 1;
    const identifier = isTemplate ? { start: word.start + 1, end: word.end } : word;
    const name = text.slice(identifier.start, identifier.end);
    return role === 'COMMENT' || /^\p{Nd}/u.test(name) || isReservedWord(file.languageId, name) ? undefined : identifier;
}

/** Returns the maximal run of identifier characters touching `offset`. */
export function wordAt(text: string, offset: number): OffsetRange | undefined {
    if (offset < 0 || offset > text.length) {
        return undefined;
    }
    let start = offset;
    while (start > 0 && isIdentifierPart(text.charAt(start - 1))) {
        start--;
    }
    let end = offset;
    while (end < text.length && isIdentifierPart(text.charAt(end))) {
        end++;
    }
    return start < end ? { start, end } : undefined;
}

/**
 * Finds occurrences of `identifier` by name: whole words outside of comments and strings within the innermost function
 * around it. Outside of functions, and for the name a block itself declares, the whole file is searched. Returns nothing
 * when `identifier` lies inside of a string.
 */
export function occurrencesByName(file: FadeSource, identifier: OffsetRange): OffsetRange[] {
    const { source, blocks, lexicalMap } = file;
    if (lexicalMap.roleAt(identifier.start) !== 'CODE') {
        return [];
    }
    const word = source.text.slice(identifier.start, identifier.end);
    const line = source.lineAt(identifier.start);
    const declaresBlock = blocks.some(
        (block) => DECLARATION_KINDS.has(block.kind) && block.symbolName === word && containsLine(headerLines(file, block), line),
    );
    const [innermostFunction] = blocks
        .filter((block) => block.kind === 'FUNCTION' && line >= block.startLine && line <= block.endLine)
        .sort((a, b) => lineCountOf(a) - lineCountOf(b));
    const scope =
        declaresBlock || innermostFunction === undefined
            ? undefined
            : { start: source.offsetAt(innermostFunction.startLine, 0), end: source.offsetAt(innermostFunction.endLine, Infinity) };
    return wordOccurrences(source.text, word, scope).filter((occurrence) => lexicalMap.roleAt(occurrence.start) === 'CODE');
}

/** Finds every whole-word match of `word` within `scope` of `text`, in comments and strings as well. */
export function wordOccurrences(text: string, word: string, scope: OffsetRange = { start: 0, end: text.length }): OffsetRange[] {
    const occurrences: OffsetRange[] = [];
    for (let start = text.indexOf(word, scope.start); start >= 0; start = text.indexOf(word, start + word.length)) {
        const end = start + word.length;
        if (end > scope.end || word === '') {
            break;
        }
        if (!isIdentifierPart(text.charAt(start - 1)) && !isIdentifierPart(text.charAt(end))) {
            occurrences.push({ start, end });
        }
    }
    return occurrences;
}

/**
 * Returns the lines related to a symbol: every line of its `occurrences` plus the declaration headers of the functions
 * and types around them, so that readers keep their orientation.
 */
export function linesRelatedToOccurrences(file: FadeSource, occurrences: readonly OffsetRange[]): Set<number> {
    const { source, blocks } = file;
    const occupied = occurrences.map(({ start, end }) => ({ start: source.lineAt(start), end: source.lineAt(Math.max(end - 1, start)) }));
    const headers = blocks
        .filter((block) => DECLARATION_KINDS.has(block.kind))
        .filter((block) => occupied.some((lines) => lines.end >= block.startLine && lines.start <= block.endLine))
        .map((block) => headerLines(file, block));
    return new Set([...occupied, ...headers].flatMap(linesIn));
}

/**
 * Returns the block whose head (leading comments, first line, declaration header, inner docstring, or closing marker
 * comment) contains `line`. When several match, the one starting last wins, then the longest.
 */
export function blockWithHeadAt(file: FadeSource, line: number): SemanticBlock | undefined {
    return file.blocks
        .filter((block) => line >= block.startLine && line <= block.endLine && isHeadLine(file, block, line))
        .sort((a, b) => b.startLine - a.startLine || b.endLine - a.endLine)[0];
}

function isHeadLine(file: FadeSource, block: SemanticBlock, line: number): boolean {
    const headEnd = Math.max(block.annotationTargetLine, headerLines(file, block).end);
    return (
        line <= headEnd ||
        (block.docLines !== undefined && containsLine(block.docLines, line)) ||
        (line === block.endLine && file.isCommentOnly(line)) ||
        // The comment lines following a `@step` marker describe the step
        (block.startLine === headEnd && linesIn({ start: block.startLine, end: line }).every((above) => file.isCommentOnly(above)))
    );
}

/**
 * Returns the lines holding the declaration header of `block`, or its first code line when it has none. Leading comments
 * and annotations are not part of the header.
 */
export function headerLines(file: FadeSource, block: SemanticBlock): LineRange {
    const fallback = { start: block.annotationTargetLine, end: block.annotationTargetLine };
    // White space is ignored because the header of a block is collapsed into one line
    const withoutSpaces = (text: string): string => text.replace(/[ \t-\r]+/g, '');
    const header = withoutSpaces(block.header ?? '');
    if (header === '') {
        return fallback;
    }
    const lastLine = Math.min(block.endLine, file.source.lines.length - 1);
    const codeOf = (line: number): string => withoutSpaces(file.source.line(line));
    const start = linesIn({ start: block.annotationTargetLine, end: lastLine }).find((line) => {
        const code = codeOf(line);
        return !file.isCommentOnly(line) && (code.includes(header) || (code !== '' && header.startsWith(code)));
    });
    if (start === undefined) {
        return fallback;
    }
    let end = start;
    let covered = codeOf(start);
    while (end < lastLine && covered.length < header.length && header.startsWith(covered)) {
        end++;
        covered += codeOf(end);
    }
    return { start, end };
}

/** Returns the contiguous line ranges of a file with `lineCount` lines that contain no `related` line. */
export function fadedLineRanges(related: ReadonlySet<number>, lineCount: number): LineRange[] {
    if (related.size === 0) {
        return [];
    }
    const boundaries = [...[...related].sort((a, b) => a - b), lineCount];
    return boundaries
        .map((line, index) => ({ start: (boundaries[index - 1] ?? -1) + 1, end: line - 1 }))
        .filter(({ start, end }) => start <= end);
}

function linesIn({ start, end }: LineRange): number[] {
    return Array.from({ length: Math.max(end - start + 1, 0) }, (_, index) => start + index);
}
