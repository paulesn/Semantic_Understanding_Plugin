import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { LanguageSupport } from '../../../src/core/lang/languageSupport.ts';
import { python } from '../../../src/languages/python.ts';
import { rust } from '../../../src/languages/rust.ts';
import { parseSource, readFixtures } from '../paritySupport.ts';
import { assertFast } from '../textSupport.ts';

/** Nesting that would overflow the stack of a recursive tree walk. */
const DEPTH = 1500;

/** Analyzes `text` and checks everything that must hold for any input. */
async function assertSound(language: LanguageSupport, text: string, place: string): Promise<void> {
    const source = await parseSource(language, `sample.${language.fileExtensions[0] ?? ''}`, text);
    try {
        const spans = new Set<string>();
        let previousStart = 0;
        let previousEnd = Infinity;
        for (const block of language.extractBlocks(source)) {
            const { startLine, endLine, annotationTargetLine: target, insertionLine, docLines } = block;
            const where = `${place}: ${startLine + 1}-${endLine + 1} ${block.summary}`;
            assert.ok(startLine >= 0 && startLine < endLine && endLine < source.lines.length, `range of ${where}`);
            assert.ok(startLine > previousStart || (startLine === previousStart && endLine < previousEnd), `order of ${where}`);
            assert.ok(startLine <= target && target <= endLine, `target of ${where}`);
            assert.ok(insertionLine === undefined || (insertionLine > startLine && insertionLine <= endLine), `insertion into ${where}`);
            assert.ok(docLines === undefined || (docLines.start >= startLine && docLines.start <= docLines.end && docLines.end <= endLine), `docs of ${where}`);
            assert.ok(block.summary.trim() !== '' && !block.summary.includes('\n') && !block.header?.includes('\n'), `text of ${where}`);
            assert.ok(!spans.has(`${target}:${endLine}`), `duplicate ${where}`);
            spans.add(`${target}:${endLine}`);
            [previousStart, previousEnd] = [startLine, endLine];
        }
        let previousOffset = 0;
        for (const { offset, line, label } of language.findExitPoints(source)) {
            assert.ok(offset >= previousOffset && offset < source.text.length && line === source.lineAt(offset), `${place}: position of ${label}`);
            assert.notEqual(label, '', `${place}: label in line ${line + 1}`);
            previousOffset = offset;
        }
    } finally {
        source.tree?.delete();
    }
}

for (const language of [rust, python]) {
    for (const { fileName, text } of readFixtures(language.id)) {
        test(`${language.id}: ${fileName}: unfinished code yields sound blocks`, async () => {
            for (let offset = 0; offset < text.length; offset += 97) {
                await assertSound(language, text.slice(0, offset), `${fileName} up to ${offset}`);
                await assertSound(language, text.slice(offset), `${fileName} from ${offset}`);
                await assertSound(language, text.slice(0, offset) + text.slice(offset + 5), `${fileName} without 5 characters at ${offset}`);
            }
        });
    }
}

test('rust: deeply nested code is analyzed', async () => {
    const sources = {
        blocks: `fn f() {\n${'if a {\n'.repeat(DEPTH)}${'}\n'.repeat(DEPTH)}}`,
        chain: `fn f() {\nitems\n${'.map(next)?\n'.repeat(DEPTH)};\n}`,
        macros: `fn f() {\n${'format!(\n'.repeat(DEPTH)}x?${')'.repeat(DEPTH)};\n}`,
        unclosed: `fn f() {\n${'match x {\n'.repeat(DEPTH)}`,
    };
    for (const [name, text] of Object.entries(sources)) {
        await assertSound(rust, text, name);
    }
});

test('python: deeply nested code is analyzed', async () => {
    const sources = {
        chain: `x = (items\n${'.map(next)\n'.repeat(DEPTH)})`,
        comprehensions: `${'[\n'.repeat(DEPTH)}x${' for y in z]'.repeat(DEPTH)}`,
        branches: `if a:\n    b\n${'elif c:\n    d\n'.repeat(DEPTH)}`,
        parentheses: `x = ${'await (\n'.repeat(DEPTH)}y${')'.repeat(DEPTH)}`,
        unclosed: 'f(\n'.repeat(DEPTH),
    };
    for (const [name, text] of Object.entries(sources)) {
        await assertSound(python, text, name);
    }
});

test('rust, python: long chains and comments take no longer than their length requires', async () => {
    const count = 20_000;
    const sources = [
        [rust, `fn f() {\na${'.b()'.repeat(count)};\n}`],
        [rust, `fn f() {\nif a {\n}${' else if a {\n}'.repeat(count)}\n}`],
        [rust, `/**${' * a\n'.repeat(200_000)}*/\nfn f() {\n}`],
        [rust, `${'/** a */\n'.repeat(count)}fn f() {\n}`],
        [python, `x = a${'.b()'.repeat(100_000)}\n`],
        [python, `${'# a\n'.repeat(500_000)}if b:\n    c()\n`],
    ] as const;
    for (const [language, text] of sources) {
        const source = await parseSource(language, `sample.${language.fileExtensions[0] ?? ''}`, text);
        assertFast(() => [language.extractBlocks(source), language.findExitPoints(source)]);
        source.tree?.delete();
    }
});
