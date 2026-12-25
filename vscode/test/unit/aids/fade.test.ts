import assert from 'node:assert/strict';
import { type TestContext, test } from 'node:test';
import { newBlock, type SemanticBlock } from '../../../src/core/blocks/models.ts';
import { FadeSource, wordOccurrences } from '../../../src/core/fade/fadeRanges.ts';
import { C_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import type { LanguageSupport, OffsetRange } from '../../../src/core/lang/languageSupport.ts';
import { ParsedSource } from '../../../src/core/source.ts';
import { type LanguageServer, OccurrenceFinder, type SearchedFile } from '../../../src/editor/fade/occurrenceFinder.ts';
import { dimmedLines, findRelatedLines, type Focus, hasRelatedLine, isSameTarget } from '../../../src/editor/fade/relatedLines.ts';
import { rust } from '../../../src/languages/rust.ts';

const TEXT = `use crate::sum;

fn total(items: &[u32]) -> u32 {
    let mut sum = 0; // the sum
    for item in items {
        sum += item;
    }
    sum
}

fn other(sum: u32) -> u32 {
    sum + 1
}`;

const TOTAL = newBlock({ startLine: 2, endLine: 8, summary: 'total', kind: 'FUNCTION', header: 'fn total(items: &[u32]) -> u32', symbolName: 'total' });
const LOOP = newBlock({ startLine: 4, endLine: 6, summary: 'for item in items', kind: 'LOOP' });
const OTHER = newBlock({ startLine: 10, endLine: 12, summary: 'other', kind: 'FUNCTION', header: 'fn other(sum: u32) -> u32', symbolName: 'other' });

const SOURCE = new ParsedSource(TEXT);

function fadeSource(blocks: readonly SemanticBlock[] = [TOTAL, LOOP, OTHER]): FadeSource {
    return new FadeSource(SOURCE, blocks, C_STYLE, 'rust');
}

function focus(text: string, cardLines?: Focus['cardLines']): Focus {
    const offset = TEXT.indexOf(text);
    assert.ok(offset >= 0, text);
    return { offset, cardLines };
}

function identifier(text: string, shift = 0): OffsetRange {
    const start = TEXT.indexOf(text) + shift;
    return { start, end: start + (/^\w+/.exec(TEXT.slice(start))?.[0].length ?? 0) };
}

/** Finds nothing but the lines given for each symbol. */
function searchFor(lines: Readonly<Record<string, readonly number[]>>): (identifier: OffsetRange) => Promise<readonly OffsetRange[]> {
    return async ({ start, end }) => (lines[TEXT.slice(start, end)] ?? []).map((line) => ({ start: SOURCE.offsetAt(line, 0), end: SOURCE.offsetAt(line, 1) }));
}

async function related(candidates: readonly Focus[], search = searchFor({})): Promise<number[]> {
    return [...(await findRelatedLines(fadeSource(), candidates, search))].sort((a, b) => a - b);
}

test('fade: the lines of a symbol are those of its occurrences and of the declarations around them', async () => {
    assert.deepEqual(await related([focus('sum +=')], searchFor({ sum: [3, 5, 7] })), [2, 3, 5, 7]);
});

test('fade: a place without a symbol focuses the block beginning there', async () => {
    assert.deepEqual(await related([focus('for')]), [4, 5, 6]);
    assert.deepEqual(await related([focus('fn total')]), [2, 3, 4, 5, 6, 7, 8]);
    assert.deepEqual(await related([focus('item in')], searchFor({ item: [] })), [4, 5, 6], 'a symbol without occurrences');
});

test('fade: a place without symbol and block has no focus', async () => {
    assert.deepEqual(await related([focus('+ 1')]), []);
    assert.deepEqual(await related([]), []);
});

test('fade: the cursor only counts if there is nothing at the mouse pointer', async () => {
    const search = searchFor({ sum: [3], other: [10] });
    assert.deepEqual(await related([focus('other('), focus('sum +=')], search), [10]);
    assert.deepEqual(await related([focus('+ 1'), focus('sum +=')], search), [2, 3]);
});

test('fade: all lines behind a card are related to it', async () => {
    assert.deepEqual(await related([focus('sum +=', { start: 4, end: 6 })], searchFor({ sum: [3] })), [4, 5, 6]);
});

test('fade: moving within a word or card keeps the target', () => {
    const at = (text: string, shift: number, cardLines?: Focus['cardLines']): Focus => ({ offset: focus(text).offset + shift, cardLines });
    assert.ok(isSameTarget(TEXT, at('total(', 0), at('total(', 5)));
    assert.ok(!isSameTarget(TEXT, at('total(', 0), at('items', 1)));
    assert.ok(isSameTarget(TEXT, at('+ 1', 0), at('+ 1', 0)));
    assert.ok(!isSameTarget(TEXT, at('{', 0), at('+ 1', 0)));
    assert.ok(isSameTarget(TEXT, at('fn total', 0, { start: 2, end: 8 }), at('sum +=', 0, { start: 2, end: 8 })));
    assert.ok(!isSameTarget(TEXT, at('fn total', 0, { start: 2, end: 8 }), at('fn total', 0)));
    assert.ok(isSameTarget(TEXT, undefined, undefined));
    assert.ok(!isSameTarget(TEXT, undefined, at('total(', 0)));
});

test('fade: dims everything but related lines and the text behind cards', () => {
    assert.deepEqual(dimmedLines(new Set([3, 5]), 13, []), [{ start: 0, end: 2 }, { start: 4, end: 4 }, { start: 6, end: 12 }]);
    assert.deepEqual(dimmedLines(new Set([3, 5]), 13, [OTHER]), [{ start: 0, end: 2 }, { start: 4, end: 4 }, { start: 6, end: 9 }]);
    assert.deepEqual(dimmedLines(new Set(), 13, [OTHER]), [], 'nothing is dimmed without a focus');
});

test('fade: a card is related if any of its lines is', () => {
    assert.ok(hasRelatedLine(TOTAL, new Set([1, 5])));
    assert.ok(hasRelatedLine(TOTAL, new Set([8])));
    assert.ok(!hasRelatedLine(TOTAL, new Set([1, 9])));
});

/** A language server whose answers can be exchanged, recording the requests. */
class FakeServer implements LanguageServer {
    readonly requests: string[] = [];
    references: LanguageServer['references'];
    highlights: LanguageServer['highlights'];

    constructor({ references = async () => [], highlights = async () => [] }: Partial<LanguageServer> = {}) {
        this.references = (offset) => {
            this.requests.push('references');
            return references(offset);
        };
        this.highlights = (offset) => {
            this.requests.push('highlights');
            return highlights(offset);
        };
    }
}

const PLAIN: LanguageSupport = { ...rust, findRelatedOccurrences: () => null };

function searched(server: LanguageServer, language: LanguageSupport = PLAIN): SearchedFile {
    return { fade: fadeSource(), source: SOURCE, language, server };
}

function linesOf(occurrences: readonly OffsetRange[]): number[] {
    return occurrences.map(({ start }) => SOURCE.lineAt(start));
}

const SUM = identifier('sum +=');
/** Answer of a server that knows more than names. */
const SEMANTIC = [identifier('sum = 0'), SUM];
const BY_NAME = [3, 5, 7];

/** Lets promises settle without advancing the time. */
async function settle(): Promise<void> {
    for (let turn = 0; turn < 20; turn++) {
        await Promise.resolve();
    }
}

test('occurrences: the search of the language comes first', async () => {
    const server = new FakeServer({ references: async () => SEMANTIC });
    const finder = new OccurrenceFinder();
    assert.deepEqual(await finder.find(searched(server, { ...PLAIN, findRelatedOccurrences: () => [SUM] }), SUM), [SUM]);
    assert.deepEqual(await finder.find(searched(server, { ...PLAIN, findRelatedOccurrences: () => [] }), SUM), [], 'it knows that there are none');
    assert.deepEqual(server.requests, []);
});

test('occurrences: references are preferred and remembered', async () => {
    const server = new FakeServer({ references: async () => SEMANTIC });
    const finder = new OccurrenceFinder();
    const file = searched(server);
    assert.deepEqual(await finder.find(file, SUM), SEMANTIC);
    assert.deepEqual(await finder.find(file, SUM), SEMANTIC);
    assert.deepEqual(server.requests, ['references']);
    await finder.find(searched(server), SUM);
    assert.deepEqual(server.requests, ['references', 'references'], 'a new version of the file is searched again');
});

test('occurrences: highlights are used if there are no useful references', async () => {
    const highlights = async () => SEMANTIC.map((range) => ({ ...range, isText: false }));
    const unrelated = new FakeServer({ references: async () => [identifier('total(')], highlights });
    assert.deepEqual(linesOf(await new OccurrenceFinder().find(searched(unrelated), SUM)), [3, 5], 'references not including the symbol itself');
    const failing = new FakeServer({ references: () => Promise.reject(new Error('crashed')), highlights });
    assert.deepEqual(linesOf(await new OccurrenceFinder().find(searched(failing), SUM)), [3, 5]);
    assert.deepEqual(failing.requests, ['references', 'highlights']);
});

test('occurrences: without a language server, names are compared', async () => {
    assert.deepEqual(linesOf(await new OccurrenceFinder().find(searched(new FakeServer()), SUM)), BY_NAME);
    const failing = new FakeServer({ references: () => Promise.reject(new Error()), highlights: () => Promise.reject(new Error()) });
    assert.deepEqual(linesOf(await new OccurrenceFinder().find(searched(failing), SUM)), BY_NAME);
});

test("occurrences: VS Code's own text search does not count as highlights", async () => {
    const words = wordOccurrences(TEXT, 'sum');
    assert.ok(words.length > BY_NAME.length);
    const textual = new FakeServer({ highlights: async () => words.map((range) => ({ ...range, isText: true })) });
    assert.deepEqual(linesOf(await new OccurrenceFinder().find(searched(textual), SUM)), BY_NAME);
    const some = new FakeServer({ highlights: async () => SEMANTIC.map((range) => ({ ...range, isText: true })) });
    assert.deepEqual(linesOf(await new OccurrenceFinder().find(searched(some), SUM)), [3, 5], 'a language server that does not tell kinds');
});

test('occurrences: a slow server is not waited for and gets no further requests', async (context: TestContext) => {
    context.mock.timers.enable({ apis: ['setTimeout'] });
    let answer = (_: readonly OffsetRange[]): void => {};
    const server = new FakeServer({ references: () => new Promise((resolve) => (answer = resolve)), highlights: () => new Promise(() => {}) });
    const finder = new OccurrenceFinder();
    const file = searched(server);

    const first = finder.find(file, SUM);
    await settle();
    context.mock.timers.tick(600);
    await settle();
    assert.deepEqual(server.requests, ['references', 'highlights']);
    context.mock.timers.tick(300);
    assert.deepEqual(linesOf(await first), BY_NAME);

    const second = finder.find(file, identifier('items:'));
    await settle();
    assert.deepEqual(server.requests, ['references', 'highlights', 'highlights'], 'the server is still busy with the references');
    context.mock.timers.tick(300);
    assert.deepEqual(linesOf(await second), [2, 4]);

    answer(SEMANTIC);
    await settle();
    assert.deepEqual(await finder.find(file, SUM), SEMANTIC, 'the late answer was remembered');
    assert.equal(server.requests.length, 3);
    void finder.find(file, identifier('items:'));
    assert.equal(server.requests.at(-1), 'references', 'the server is asked again');
});
