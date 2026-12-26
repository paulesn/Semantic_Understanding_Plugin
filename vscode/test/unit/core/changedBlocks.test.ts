import assert from 'node:assert/strict';
import { test } from 'node:test';
import { newBlock, type SemanticBlock } from '../../../src/core/blocks/models.ts';
import { type BlockChanges, describeChanges } from '../../../src/core/changes/blockChanges.ts';
import { findChangedBlocks } from '../../../src/core/changes/changedBlocks.ts';
import { findHunks, placesIn } from '../../../src/core/changes/hunks.ts';
import { hasSameLines, textVersion, type TextVersion } from '../../../src/core/changes/textVersion.ts';
import { C_STYLE, HASH_STYLE, JVM_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { rangesOf } from '../lineRanges.ts';

/** Blocks of `text`: `name {` up to the `}` on the same level is a function, `// name {` up to `// }` something described. */
function version(text: string): TextVersion {
    const lines = text.split('\n');
    const open: number[] = [];
    const blocks: SemanticBlock[] = [];
    lines.forEach((line, index) => {
        const start = /^\s*(?:\/\/ )?}/.test(line) ? open.pop() : undefined;
        if (start !== undefined) {
            const [, comment, name = ''] = /^\s*(\/\/ )?}?,? ?(\w*)/.exec(lines[start] ?? '') ?? [];
            const isFunction = comment === undefined && name !== '' && name !== 'if';
            const declaration = isFunction ? { header: `fun ${name}()`, symbolName: name, kind: 'FUNCTION' as const } : { kind: 'CONTROL_FLOW' as const };
            blocks.push(newBlock({ startLine: start, endLine: index, summary: name, hasExplicitDescription: comment !== undefined, ...declaration }));
        }
        if (line.trimEnd().endsWith('{')) {
            open.push(index);
        }
    });
    blocks.sort((a, b) => a.startLine - b.startLine || b.endLine - a.endLine);
    return textVersion(lines, blocks, C_STYLE);
}

function describe({ changed, cards, openLines }: BlockChanges): string {
    const names = (blocks: readonly SemanticBlock[]): string => blocks.map(({ summary }) => summary).join(' ');
    return `open: ${names(changed)} | cards: ${names(cards)} | lines: ${rangesOf(openLines).map(({ start, end }) => `${start}-${end}`).join(' ')}`;
}

const compare = (former: string, current: string): string => describe(findChangedBlocks(version(former), version(current)));
const message = (former: string, current: string): string => describeChanges(findChangedBlocks(version(former), version(current)), 'today');

test('changed blocks: everything around a change is open, everything else is not', () => {
    const former = 'a {\nx\nb {\ny\n}\nc {\nz\n}\n}\nd {\n}';
    assert.equal(compare(former, former.replace('y', 'y2')), 'open: a b | cards: c d | lines: 0-4 8-8');
    assert.equal(compare(former, former.replace('x\n', '')), 'open: a | cards: b c d | lines: 0-0 7-7');
    assert.equal(compare(former, former.replace('d {', '\n\n  d {  ')), 'open:  | cards: a b c d | lines: ');
});

test('changed blocks: of several copies, nobody can tell which one is new', () => {
    const block = 'a {\nx\n}\n';
    assert.equal(compare(block, block + block), 'open: a a | cards:  | lines: 0-5');
    assert.equal(compare(block + block, block), 'open:  | cards: a | lines: ');
    // Only the one outside can be new, as the block around the other one is known
    assert.equal(compare(`b {\n${block}}\n`, `b {\n${block}}\n${block}`), 'open: a | cards: b a | lines: 5-7');
});

test('changed blocks: blocks that say more than their card stay code', () => {
    const former = 'a {\nif {\nx\n}\n// told {\nx\n// }\nif {\n1\n2\n3\n4\n}\nif {\n1\n2\n3\n}\ny\n}';
    assert.equal(compare(former, former.replace('y', 'z')), 'open: a | cards: told if | lines: 0-3 13-19');
});

test('changed blocks: a line that belongs to an open block is not hidden', () => {
    const former = 'a {\n1\n2\n3\n4\n}, b {\n1\n2\n3\n4\n}\n';
    assert.equal(compare(former, former), 'open:  | cards: a b | lines: ');
    assert.equal(compare(former, former.replace('1\n2', '1\n5\n2')), 'open: a | cards:  | lines: 0-6');
});

test('changed blocks: lines outside of blocks', () => {
    const former = 'one\ntwo\n\nthree\nfour\na {\n}\nfive';
    assert.equal(compare(former, former.replace('two', 'new')), 'open:  | cards: a | lines: 1-1');
    assert.equal(compare(former, former.replace('two\n', '')), 'open:  | cards: a | lines: 0-0 2-2');
    assert.equal(compare(former, former.replace('one\n', '')), 'open:  | cards: a | lines: 0-0', 'the first line of all');
    assert.equal(compare('one\ntwo', 'one'), 'open:  | cards:  | lines: 0-0', 'the last line of all, without any blank line');
    assert.equal(compare(former, former.replace('\nfive', '')), 'open:  | cards: a | lines: ');
    assert.equal(compare(former, `${former}\nsix`), 'open:  | cards: a | lines: 8-8');
    assert.equal(compare(former, ''), 'open:  | cards:  | lines: ');
    assert.equal(compare('', 'one'), 'open:  | cards:  | lines: 0-0');
});

test('changed blocks: tells what has changed', () => {
    const former = 'import\na {\nx\nif {\ny\n}\n}\nb {\n}';
    assert.equal(message(former, former.replace('y', 'z')), '1 block changed since today.');
    assert.equal(message(former, former.replace('x', 'z').replace('y', 'z')), '2 blocks changed since today.');
    assert.equal(message(former, former.replace('import\n', '').replace('y', 'z')), '1 block and other code changed since today.');
    assert.equal(message(former, former.replace('import', 'import2')), 'Code outside of blocks changed since today.');
    assert.equal(message(former, 'b {\n}\nimport\na {\nx\nif {\ny\n}\n}'), 'No block changed since today. Some blocks were moved or removed.');
    assert.equal(message(former, former.replace('b {\n}', '')), 'No block changed since today. Removed: b.');
    assert.equal(message(former, 'import\nif {\ny\n}'), 'No block changed since today. Removed: a and b.');
});

test('changed blocks: tells about blocks that were moved or removed, whatever else has changed', () => {
    const former = 'if {\ncheck\n}\nif {\nx\n}\nb {\ny\n}\nc {\n}\nend';
    const without = former.replace('if {\ncheck\n}\n', '');
    assert.equal(message(former, without), 'No block changed since today. Some blocks were moved or removed.');
    assert.equal(message(former, without.replace('y', 'z')), '1 block changed since today. Other blocks were moved or removed.');
    assert.equal(message(former, without.replace('c {\n}\n', '')), 'No block changed since today. Removed: c. Other blocks were moved or removed.');
    assert.equal(message(former, without.replace('end', 'END')), 'Code outside of blocks changed since today. Some blocks were moved or removed.');
    const swapped = 'b {\ny\n}\nif {\ncheck\n}\nif {\nx\n}\nc {\n}\nend';
    assert.equal(message(former, swapped.replace('x', 'z')), '1 block changed since today. Other blocks were moved or removed.');
    assert.equal(message(former, `end\n${former.replace('\nend', '')}`), 'Code outside of blocks changed since today.', 'a line');
    assert.equal(message(former, former.replace('check', 'test')), '1 block changed since today.');
    assert.equal(message('a {\nif {\nx\n}\n}\nb {\n}', 'b {\n}'), 'No block changed since today. Removed: a.', 'with the block inside');
});

test('changed blocks: tells what is gone from a block that was renamed or changed otherwise', () => {
    const former = 'a {\nb {\n1\n}\nc {\n2\n}\nif {\n3\n}\nd {\n4\n}\n}';
    const renamed = former.replace('a {', 'z {');
    assert.equal(message(former, renamed), '1 block changed since today. Removed: a.');
    assert.equal(message(former, renamed.replace('c {\n2\n}\n', '')), '1 block changed since today. Removed: a and c.');
    assert.equal(message(former, renamed.replace('if {\n3\n}\n', '')), '1 block changed since today. Removed: a. Other blocks were moved or removed.');
    assert.equal(message(former, 'z {\n}'), '1 block changed since today. Removed: a.', 'nothing is left of it');
    const guarded = former.replace('c {', 'guard\nc {');
    assert.equal(message(guarded, former.replace('4', '5')), '2 blocks changed since today.', 'a line between two cards');
});

test('changed blocks: counts changes that made a block look like another one', () => {
    const former = 'a {\nif {\nx\nb {\n1\n}\n}\n}\nc {\nif {\ny\nd {\n2\n}\n}\n}';
    assert.equal(message(former, former.replace('x', 'y').replace('1', '3')), '2 blocks changed since today.');
});

test('changed blocks: names what is not there anymore', () => {
    const type = (name: string, ...methods: readonly string[]): string => `${name} {\n${methods.map((method) => `${method} {\n${name} ${method}\n}\n`).join('')}}\n`;
    const removed = (former: string, current: string): string => findChangedBlocks(version(former), version(current)).removed.join(', ');
    const former = type('A', 'run', 'stop') + type('B', 'run', 'stop');
    assert.equal(removed(former, type('A', 'run', 'stop')), 'B', 'without its methods');
    assert.equal(removed(former, type('A', 'run', 'stop') + type('B', 'run')), 'fun stop() in B');
    assert.equal(removed(former, type('C', 'run', 'stop') + type('B', 'run', 'stop')), 'A', 'renamed, still with its methods');
    assert.equal(removed(former, `${type('A', 'run')}${type('B', 'run')}stop {\nA stop\n}\nstop {\nB stop\n}`), '', 'moved');
    // Nobody can tell this from moving and changing it
    const replaced = `${former.replace('stop {\nA stop\n}\n', '')}${type('C', 'stop')}`;
    assert.equal(message(former, replaced), '3 blocks changed since today. Other blocks were moved or removed.');
    assert.equal(removed(former, type('A', 'run', 'stop').replace('A run', 'changed')), 'B', 'the method of the other type');
    assert.equal(removed('a {\n}\na {\nx\n}', 'a {\n}'), 'fun a()', 'one of two overloads');

    assert.equal(removed('a {\nx\n}', 'fun a() = x'), '', 'on a single line');
    assert.equal(removed('a {\nx\n}', 'return a(b)'), '', 'what is at its place still mentions it');
    assert.equal(removed('a {\nx\n}\nend', 'end\nreturn a(b)'), 'a', 'something else mentions it');
    assert.equal(removed('a {\nx\n}\na {\n}', 'fun a() = x'), 'a', 'only one of them');
    assert.equal(removed('a {\nx\n}', 'fun ab() = x'), 'a');
    assert.equal(removed('a {\nx\n}\nfun a() = y', 'fun a() = y'), 'a', 'that line was there before');

    const many = ['a', 'b', 'c', 'd', 'e'].map((name) => `${name} {\n}`);
    assert.equal(message(many.join('\n'), many[0] ?? ''), 'No block changed since today. Removed: b, c, d and e.');
    assert.equal(message(many.join('\n'), ''), 'No block changed since today. Removed: a, b, c and 2 more.');
});

test('text version: white space only counts where it means something', () => {
    const keys = (syntax: typeof C_STYLE, ...lines: readonly string[]): readonly (string | undefined)[] => textVersion(lines, [], syntax).keys;
    assert.deepEqual(keys(C_STYLE, '  a b ', ' ', '\t}', ''), ['a b', undefined, '}', undefined]);
    assert.deepEqual(keys(HASH_STYLE, '  a: ', '   ', '    b'), ['  a:', undefined, '    b']);
    assert.deepEqual(keys(JVM_STYLE, ' a = """ ', '  b ', '', '  """ '), ['a = """ ', '  b ', '', '  """']);

    const same = (a: string, b: string): boolean => hasSameLines(version(a), version(b));
    assert.ok(same('a\n\n  b', ' a \nb\n'));
    assert.ok(!same('a\nb', 'b\na'));
    assert.ok(!same('a\nb', 'a'));
    assert.ok(!same('a', 'a\nb'));
    assert.ok(same('', '\n'));
});

/** The places that differ between two texts of single characters: the former characters, the current ones, and where they are. */
function hunksOf(former: string, current: string): string {
    const describe = (text: string, start: number, end: number): string => (start === end ? '' : text.slice(start, end));
    return findHunks([...former], [...current])
        .map(({ formerStart, formerEnd, start, end }) => `${describe(former, formerStart, formerEnd)}>${describe(current, start, end)}@${start}`)
        .join(' ');
}

test('hunks: finds the places that differ', () => {
    assert.equal(hunksOf('abc', 'abc'), '');
    assert.equal(hunksOf('', ''), '');
    assert.equal(hunksOf('abc', 'axc'), 'b>x@1');
    assert.equal(hunksOf('abc', 'ac'), 'b>@1');
    assert.equal(hunksOf('ac', 'abc'), '>b@1');
    assert.equal(hunksOf('abc', ''), 'abc>@0');
    assert.equal(hunksOf('', 'abc'), '>abc@0');
    assert.equal(hunksOf('abcdef', 'xbcyef'), 'a>x@0 d>y@3');
    assert.equal(hunksOf('a{x}{y}{z}b', 'a{x}{z}b'), 'y}{>@5', 'one of several similar parts');
    assert.equal(hunksOf('xa{}{}{}', '{}{}y{}'), 'xa>@0 >y@4', 'nothing that occurs once is in both');
    assert.equal(hunksOf('0123456789xyz', 'xyz0123456789'), '>xyz@0 xyz>@13', 'the longer part stays');
    assert.equal(hunksOf('xyz0123456789', '0123456789xyz'), 'xyz>@0 >xyz@10');
});

test('hunks: tells where each of the former lines is', () => {
    const places = (former: string, current: string): string =>
        placesIn(findHunks([...former], [...current]), former.length)
            .map((place) => ('line' in place ? `${place.line}` : `#${place.hunk}`))
            .join(' ');
    assert.equal(places('abc', 'abc'), '0 1 2');
    assert.equal(places('abcdef', 'xxbcef'), '#0 2 3 #1 4 5');
    assert.equal(places('ab', 'cab'), '1 2');
    assert.equal(places('ab', ''), '#0 #0');
});

test('hunks: copes with any text', () => {
    const count = (former: readonly string[], current: readonly string[]): number =>
        findHunks(former, current).reduce((sum, { formerStart, formerEnd, start, end }) => sum + formerEnd - formerStart + end - start, 0);
    const lines = (length: number, text: (index: number) => string): string[] => Array.from({ length }, (_, index) => text(index));
    // Every division makes only one more line unique
    const nested = Array.from({ length: 8000 }, (_, index) => [`${index}`, `${index + 1}`]).flat();
    assert.ok(count(nested, [...nested].reverse()) > 0);
    assert.equal(count(lines(30_000, (index) => `a${index}`), lines(30_000, (index) => `b${index}`)), 60_000);
    assert.ok(count(lines(30_000, (index) => `${index % 7}`), lines(29_000, (index) => `${index % 5}`)) <= 59_000);
});
