import assert from 'node:assert/strict';
import { test } from 'node:test';
import { tsjs } from '../../../src/languages/tsjs.ts';
import { parseSource, readFixtures } from '../paritySupport.ts';

// Files are analyzed while the user types, when the syntax tree contains errors and lacks tokens

/** Checks the invariants the editor relies on: lines inside of the file, and blocks that are nested or disjoint. */
async function analyze(fileName: string, text: string): Promise<void> {
    const source = await parseSource(tsjs, fileName, text);
    const spans = new Set<string>();
    for (const { startLine, endLine, summary } of tsjs.extractBlocks(source)) {
        const span = `${startLine}-${endLine}`;
        assert.ok(0 <= startLine && startLine < endLine && endLine < source.lines.length, `${span} in ${fileName}:\n${text}`);
        assert.ok(!spans.has(span), `${span} is covered twice in ${fileName}:\n${text}`);
        assert.notEqual(summary, '');
        spans.add(span);
    }
    for (const { offset, line, label } of tsjs.findExitPoints(source)) {
        assert.equal(source.lineAt(offset), line);
        assert.notEqual(label, '');
    }
    for (let line = 0; line < source.lines.length; line++) {
        assert.ok(tsjs.commentSyntaxAt?.(source, source.offsetAt(line, 0)));
    }
    source.tree?.delete();
}

test('tsjs: tolerates incomplete constructs', async () => {
    const snippets = [
        ...['function', 'function (', 'const a = (', 'const a = () =>\n', 'const = () => {\n}', 'class {\n}'],
        ...['class A extends {\n}', 'interface {\n}', 'type\n= A', 'type A =\n', 'enum {\n}', 'namespace {\n}'],
        ...['declare module {\n}', 'if (\n) {\n}', 'for (\n) {\n}', 'for await {\n}', 'while\n{\n}', 'do {\n}'],
        ...['switch {\ncase\n}', 'switch (a) {\ncase 1:\ncase 2:\n}', 'try {\n', 'try {\n} catch (', 'a:\n'],
        ...['@\nclass A {\n}', '@(\n) class A {\n}', 'useEffect(() => {\n', 'useEffect(\n)', 'it(\n', "it('a',\n"],
        ...['Promise.all(\n', 'z.object(\n', 'a\n.then(\n', 'a.map(\n).filter(\n', 'const a = <div>\n{'],
        ...['const a = <div>\n{a &&\n}', 'const a = <div>\n{a ?\n}</div>', 'const a = <\n', 'const { = {\n\n\n\n}'],
        ...['export default\n', 'module.exports =\n', '/** open', '', 'return', 'break', 'break a', 'continue', 'throw'],
        ...['await', 'for await', 'for await (', 'try {} finally', 'Promise.reject(', 'new Promise((a, b) => b('],
        ...['process.exit', 'function* f() { yield', 'case 1: break;', 'await a<', 'a && b!', '-a!.', '<A>{b && <'],
    ];
    for (const snippet of snippets) {
        for (const fileName of ['sample.ts', 'sample.tsx', 'sample.js']) {
            await analyze(fileName, snippet);
        }
    }
});

test('tsjs: accepts files cut off anywhere or lacking a character', async () => {
    for (const { fileName, text } of readFixtures('tsjs')) {
        for (let length = 0; length <= text.length; length += 13) {
            await analyze(fileName, text.slice(0, length));
            await analyze(fileName, text.slice(0, length) + text.slice(length + 1));
        }
    }
});

test('tsjs: handles deep nesting without overflowing the stack', async () => {
    const count = 1_000;
    const cases = [
        ...['f(() => {\n', '(', '[\n', '{', 'if (a) {\n', 'if (a) {} else ', 'a: ', '(a) => ', 'x ? y : ', '!', 'await ', 'a && b!.c + '],
        ...['<a>\n{b && ', '<a>', 'try {\n} catch (e) {\n', 'switch (a) {\ncase 1: ', 'class A { m() {\n', '`${', '@a(\n', 'new '],
        ...['a!.b', '.then(() => {\n})', 'case 1:\n', 'return ', 'x = {\na: ', 'namespace A {\n'],
    ];
    const closers: Readonly<Record<string, string>> = { '(': ')', '[': ']', '{': '}' };
    for (const unit of cases) {
        const closing = [...unit.replace('() =>', '').replace(/\([^)]*\)|\{\}|\[\]/g, '')]
            .map((char) => closers[char] ?? '')
            .reverse()
            .join('');
        await analyze('sample.tsx', unit.repeat(count));
        await analyze('sample.tsx', unit.repeat(count) + closing.repeat(count));
        await analyze('sample.tsx', `a${unit.repeat(count)}`);
    }
});

test('tsjs: a method may have any number of decorators', async () => {
    const source = await parseSource(tsjs, 'sample.ts', `class A {\n${'@B()\n'.repeat(100)}c() {\nd();\n}\n}`);
    const [, method] = tsjs.extractBlocks(source);
    assert.deepEqual([method?.startLine, method?.annotationTargetLine, method?.endLine], [1, 1, 103]);
    source.tree?.delete();
});
