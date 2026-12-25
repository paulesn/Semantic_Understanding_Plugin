import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mergeBlocks } from '../../../src/core/blocks/merger.ts';
import { newBlock, type SemanticBlock } from '../../../src/core/blocks/models.ts';
import { parseVirtualBlocks } from '../../../src/core/blocks/parser.ts';
import {
    blockWithHeadAt,
    fadedLineRanges,
    FadeSource,
    headerLines,
    identifierAt,
    linesRelatedToOccurrences,
    occurrencesByName,
    wordAt,
} from '../../../src/core/fade/fadeRanges.ts';
import { createBlock } from '../../../src/core/lang/blockFactory.ts';
import { C_STYLE, HASH_STYLE, JVM_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { SourceText } from '../../../src/core/source.ts';
import { trimIndent } from '../textSupport.ts';

/** A file whose functions are found by a minimal extractor: `fn name(...) {` up to the next line starting with `}`. */
function file(text: string, languageId = 'fake'): FadeSource {
    const source = new SourceText(trimIndent(text));
    const functions = source.lines.flatMap((line, startLine) => {
        const name = /^fn (\w+)/.exec(line)?.[1];
        const endLine = source.lines.findIndex((candidate, index) => index >= startLine && candidate.startsWith('}'));
        const block =
            name &&
            createBlock(source.lines, {
                ...{ startLine, endLine, kind: 'FUNCTION', fallbackSummary: `fn ${name}`, template: 'LINE_COMMENT' },
                ...{ header: line.split('{')[0]?.trim() ?? '', symbolName: name },
            });
        return block ? [block] : [];
    });
    return new FadeSource(source, mergeBlocks(parseVirtualBlocks(source, C_STYLE), functions), C_STYLE, languageId);
}

const SAMPLE = file(`
    // Sums the order.
    // Skips refunds.
    fn total(items) {
        let sum = 0; // sum of items
        // @step: Add up
        // Refunds are ignored.
        sum = sum + items;
        log("sum");
        // @end
        return sum;
    }

    fn other(sum) {
        return sum + total(1);
    }
`);

function identifier(target: FadeSource, anchor: string): string | undefined {
    const { text } = target.source;
    const found = identifierAt(target, text.indexOf(anchor));
    return found && text.slice(found.start, found.end);
}

function occurrenceLines(target: FadeSource, anchor: string): number[] {
    const { source } = target;
    const word = wordAt(source.text, source.text.indexOf(anchor));
    assert.ok(word);
    return occurrencesByName(target, word).map(({ start }) => source.lineAt(start));
}

function block(startLine: number, endLine: number, fields: Partial<SemanticBlock> = {}): SemanticBlock {
    return newBlock({ startLine, endLine, summary: 'block', kind: 'FUNCTION', ...fields });
}

test('fadeRanges: an identifier is found at both ends but not in comments, numbers, or keywords', () => {
    assert.equal(identifier(SAMPLE, 'total(items)'), 'total');
    assert.equal(identifier(SAMPLE, '(items) {'), 'total');
    assert.equal(identifier(SAMPLE, 'order.'), undefined);
    assert.equal(identifier(SAMPLE, '0;'), undefined);
    assert.equal(identifier(SAMPLE, '    let'), undefined);
    assert.equal(identifier(file('fn main() {}', 'rust'), 'fn main'), undefined);
    assert.equal(identifier(file('fn f(self) {}', 'rust'), 'self)'), 'self');
    assert.equal(identifier(file('log("Hi $name")'), '$name'), 'name');
    assert.equal(identifier(file('$el.show()'), '$el'), '$el');
});

test('fadeRanges: occurrences by name stay inside of the function and skip comments, strings, and longer words', () => {
    assert.deepEqual(occurrenceLines(file('fn f(sum) {\n    summary = sum;\n    "sum"; // sum\n}\nsum;'), 'sum)'), [0, 1]);
    assert.deepEqual(occurrenceLines(SAMPLE, 'sum = 0'), [3, 6, 6, 9]);
});

test('fadeRanges: outside of functions, and for the name a block declares, the whole file is searched', () => {
    assert.deepEqual(occurrenceLines(file('LIMIT = 3;\nfn f() {\n    return LIMIT;\n}'), 'LIMIT ='), [0, 2]);
    assert.deepEqual(occurrenceLines(SAMPLE, 'total(items)'), [2, 13]);
});

test('fadeRanges: words inside of strings have no occurrences by name', () => {
    assert.deepEqual(occurrenceLines(SAMPLE, 'sum")'), []);
});

test('fadeRanges: occurrences bring in the headers of enclosing declarations only', () => {
    const word = identifierAt(SAMPLE, SAMPLE.source.text.indexOf('sum = 0'));
    assert.ok(word);
    const related = linesRelatedToOccurrences(SAMPLE, occurrencesByName(SAMPLE, word));
    assert.deepEqual([...related].sort((a, b) => a - b), [2, 3, 6, 9]);
});

test('fadeRanges: wrapped headers are covered completely, annotations and comments are not', () => {
    const source = new SourceText(
        trimIndent(`
            /** Loads. */
            @Transactional
            public Order load(
                String id,
                boolean strict
            ) {
                return null;
            }
        `),
    );
    const target = block(0, 7, { annotationTargetLine: 1, header: 'public Order load( String id, boolean strict )' });
    const { header: _, ...withoutHeader } = target;
    const java = new FadeSource(source, [target], JVM_STYLE, 'java');
    assert.deepEqual(headerLines(java, target), { start: 2, end: 5 });
    assert.deepEqual(headerLines(java, withoutHeader), { start: 1, end: 1 });
    assert.deepEqual(headerLines(java, { ...target, header: 'not in the text' }), { start: 1, end: 1 });
});

test('fadeRanges: a header is found behind an annotation on the same line', () => {
    const target = block(0, 1, { header: 'public void run()' });
    const java = new FadeSource(new SourceText('@Override public void run() {\n}'), [target], JVM_STYLE, 'java');
    assert.deepEqual(headerLines(java, target), { start: 0, end: 0 });
});

test('fadeRanges: the head of a block covers comments, header, step description, and end marker', () => {
    const headAt = (line: number): readonly number[] | undefined => {
        const found = blockWithHeadAt(SAMPLE, line);
        return found && [found.startLine, found.endLine];
    };
    const total = [0, 10];
    const step = [4, 8];
    const expected = [total, total, total, undefined, step, step, undefined, undefined, step, undefined, undefined, undefined, [12, 14]];
    assert.deepEqual(expected.map((_, line) => headAt(line)), expected);
});

test('fadeRanges: docstring lines inside of a block belong to its head', () => {
    const target = block(0, 2, { header: 'def load()', docLines: { start: 1, end: 1 } });
    const python = new FadeSource(new SourceText('def load():\n    """Loads."""\n    return 1'), [target], HASH_STYLE, 'python');
    assert.equal(blockWithHeadAt(python, 1), target);
    assert.equal(blockWithHeadAt(python, 2), undefined);
});

test('fadeRanges: of blocks starting on the same line the longest is focused', () => {
    const outer = block(0, 3);
    const nested = new FadeSource(new SourceText('a {\n b\n }\n}'), [block(0, 2), outer], C_STYLE, 'fake');
    assert.equal(blockWithHeadAt(nested, 0), outer);
});

test('fadeRanges: faded ranges are the gaps between related lines', () => {
    const faded = (related: readonly number[], lineCount: number) =>
        fadedLineRanges(new Set(related), lineCount).map(({ start, end }) => [start, end]);
    assert.deepEqual(faded([6, 2, 5], 10), [[0, 1], [3, 4], [7, 9]]);
    assert.deepEqual(faded([0, 5], 6), [[1, 4]]);
    assert.deepEqual(faded([0, 1], 2), []);
    assert.deepEqual(faded([], 5), []);
});
