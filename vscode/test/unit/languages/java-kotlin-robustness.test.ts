import assert from 'node:assert/strict';
import { join } from 'node:path';
import { test } from 'node:test';
import { Language, Parser } from 'web-tree-sitter';
import type { LanguageSupport } from '../../../src/core/lang/languageSupport.ts';
import { java } from '../../../src/languages/java.ts';
import { kotlin } from '../../../src/languages/kotlin.ts';
import { GrammarLoader, parseText } from '../../../src/languages/treeSitter.ts';
import { parseSource, readFixtures } from '../paritySupport.ts';
import { assertFast } from '../textSupport.ts';

/** Nesting that would overflow the stack of a recursive tree walk. */
const DEPTH = 1500;

/** Analyzes `text` and checks what must hold for any input. */
async function assertSound(language: LanguageSupport, text: string, place: string): Promise<void> {
    const source = await parseSource(language, `Sample.${language.fileExtensions[0] ?? ''}`, text);
    const spans = new Set<string>();
    for (const { startLine, endLine, annotationTargetLine: target, summary, header, insertionLine, docLines } of language.extractBlocks(source)) {
        const block = `${place}: ${startLine}-${endLine} ${summary}`;
        assert.ok(startLine >= 0 && startLine < endLine && endLine < source.lines.length, block);
        assert.ok(startLine <= target && target < endLine, block);
        assert.ok(summary.trim() !== '' && !summary.includes('\n') && !header?.includes('\n'), block);
        assert.ok(insertionLine === undefined || (insertionLine > startLine && insertionLine <= endLine), block);
        assert.ok(docLines === undefined || (docLines.start >= startLine && docLines.start <= docLines.end && docLines.end <= endLine), block);
        assert.ok(!spans.has(`${target}-${endLine}`), `${block} exists twice`);
        spans.add(`${target}-${endLine}`);
    }
    let previous = 0;
    for (const { offset, line, label } of language.findExitPoints(source)) {
        assert.ok(offset >= previous && offset < source.text.length && line === source.lineAt(offset), `${place}: ${label}`);
        previous = offset;
    }
    source.tree?.delete();
}

for (const language of [java, kotlin]) {
    for (const { fileName, text } of readFixtures(language.id)) {
        test(`${language.id}: ${fileName}: unfinished code yields sound blocks`, async () => {
            const lines = text.split('\n');
            for (let count = 0; count <= lines.length; count += 2) {
                await assertSound(language, lines.slice(0, count).join('\n'), `first ${count} lines`);
                await assertSound(language, lines.slice(count).join('\n'), `all but ${count} lines`);
                await assertSound(language, lines.toSpliced(count, 1).join('\n'), `without line ${count}`);
            }
            for (let offset = 0; offset < text.length; offset += 97) {
                await assertSound(language, text.slice(0, offset) + text.slice(offset + 3), `without 3 characters at ${offset}`);
            }
        });
    }
}

test('kotlin: incomplete constructs', async () => {
    for (const source of [
        '', 'fun', 'fun (\n) {\n}', 'class {\n', 'val x by\n\n', 'val x\n  get() {\n', 'x.\n  y {\n', 'when {\n ->\n}',
        'if (\n) {\n}', 'for (\n) {\n}', 'try {\n} catch\n', 'foo?.\n?: run {\n}\n', 'enum class E {\n A(\n) {\n', '``.launch {\n\n}',
        '@\nfun f() {\n}', '/** \n@param\n*/\nfun f() {\n}', 'init {\n}', 'return ?:\n', 'typealias\n', '"""\n${\n', '/*\n{\n', '@[\n', '$$"\n',
    ]) {
        await assertSound(kotlin, source, JSON.stringify(source));
    }
});

/** The backslash keeps the parser of Kotlin busy until it runs out of memory. */
const ENDLESS = `fun a() {
    b {
        c()
        d
 \\   }

    e {
        f += c
        g("i")
    }

    h(r) {
        r.add(p)
        g("j")
    }

    // Broken
    k {
        l(p)
    }.m { q ->
        g(q)
    }
}
`;

test('kotlin: characters without a meaning are ignored', async () => {
    for (const character of ['\\', '`', '~', '$', '#', "'", '^', '\u00a7', '\u0000']) {
        const source = await parseSource(kotlin, 'Sample.kt', ENDLESS.replace('\\', () => character));
        const labels = kotlin.extractBlocks(source).map((block) => block.summary);
        assert.deepEqual(labels, ['fun a(...)', 'b { ... }', 'e { ... }', 'h(r) { ... }', 'Broken', 'k { ... }', 'm { ... }'], character);
        source.tree?.delete();
    }
});

test('treeSitter: gives up on text that the parser does not get past', async () => {
    const loader = new GrammarLoader(join(import.meta.dirname, '..', '..', '..', 'dist', 'grammars'));
    await assert.rejects(loader.parse('kotlin', ENDLESS), /could not parse/);
    const tree = await loader.parse('kotlin', 'fun a() {}');
    assert.deepEqual([tree.rootNode.hasError, tree.rootNode.endIndex], [false, 11]);
    tree.delete();
});

test('treeSitter: gives up when parsing takes too long', async () => {
    const grammars = join(import.meta.dirname, '..', '..', '..', 'dist', 'grammars');
    (await new GrammarLoader(grammars).parse('java', '')).delete();
    const parser = new Parser();
    parser.setLanguage(await Language.load(join(grammars, 'tree-sitter-java.wasm')));
    assertFast(() => assert.equal(parseText(parser, '/*\n'.repeat(50_000), 100), undefined));
    const tree = parseText(parser, 'class A {}');
    assert.equal(tree?.rootNode.hasError, false);
    tree.delete();
    parser.delete();
});

test('java: incomplete constructs', async () => {
    for (const source of [
        '', 'class', 'class {\n}', 'class A {\n void\n}', 'class A { void m() {\n switch (x) {\n case\n case 1:\n', 'class A { { try (\n) {\n} finally\n',
        'class A { int x = () ->\n {\n', 'class A { void m() { for (\n;;\n', 'enum E {\n A(\n) {\n}\n', 'class A { void m() { a.\n.b()\n.c(\n', '"""\n', '/**\n',
    ]) {
        await assertSound(java, source, JSON.stringify(source));
    }
});

test('kotlin: deeply nested code is analyzed', async () => {
    const sources = {
        lambdas: `fun f() {\n${'a {\n'.repeat(DEPTH)}${'}\n'.repeat(DEPTH)}}`,
        parentheses: `val x =\n${'('.repeat(DEPTH)}1${')'.repeat(DEPTH)}`,
        chain: `val x = items\n${'.map { it }\n'.repeat(DEPTH)}`,
        branches: `fun f() {\n${'if (a) {\n} else '.repeat(DEPTH)}{\n}\n}`,
        elvis: `val x = a\n${'?: b\n'.repeat(DEPTH)}`,
        unclosed: `${'fun f() {\n'.repeat(DEPTH)}`,
    };
    for (const [name, text] of Object.entries(sources)) {
        await assertSound(kotlin, text, name);
    }
});

test('java: deeply nested code is analyzed', async () => {
    const inMethod = (body: string): string => `class A { void m() {\n${body}\n}}`;
    const sources = {
        lambdas: inMethod(`${'a(() -> {\n'.repeat(DEPTH)}${'});\n'.repeat(DEPTH)}`),
        chain: inMethod(`items\n${'.map(next)\n'.repeat(DEPTH)};`),
        branches: inMethod(`${'if (a) {\n} else '.repeat(DEPTH)}{\n}`),
        cases: inMethod(`switch (x) {\n${'case 1:\n'.repeat(DEPTH)}a();\n}`),
        sum: inMethod(`int x = 1${'\n+ 1'.repeat(DEPTH)};`),
        unclosed: 'class A { void m() {\n'.repeat(DEPTH),
    };
    for (const [name, text] of Object.entries(sources)) {
        await assertSound(java, text, name);
    }
});
