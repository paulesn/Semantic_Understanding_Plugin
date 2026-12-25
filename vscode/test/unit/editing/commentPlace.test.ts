import assert from 'node:assert/strict';
import { test } from 'node:test';
import { newBlock } from '../../../src/core/blocks/models.ts';
import type { LanguageSupport } from '../../../src/core/lang/languageSupport.ts';
import { descriptionObstacle, markerObstacle } from '../../../src/editor/editing/commentPlace.ts';
import { LANGUAGES } from '../../../src/languages/registry.ts';
import { parseSource } from '../paritySupport.ts';
import { linesOf } from '../textSupport.ts';

const JOINED = /backslash/;
const LITERAL = /inside of a string or comment/;
const SHARED = /shares its first line/;

function languageOf(id: string): LanguageSupport {
    const language = LANGUAGES.find((candidate) => candidate.id === id);
    assert.ok(language);
    return language;
}

/** Where a description of the block containing `summary` would be written, and what is wrong with that place. */
async function describing(languageId: string, text: string, summary: string): Promise<string | undefined> {
    const language = languageOf(languageId);
    const lines = linesOf(text);
    const fileName = `sample.${language.fileExtensions[0]}`;
    const source = await parseSource(language, fileName, lines.join('\n'));
    const block = language.extractBlocks(source, { fileName, readRelative: () => undefined }).find((candidate) => candidate.summary.startsWith(summary));
    assert.ok(block, `there must be a block "${summary}"`);
    return descriptionObstacle({ lines, language }, block, block.startLine);
}

test('comment place: descriptions are not written into strings', async () => {
    const script = `
        function list(items: Item[]): string {
            return \`
                <ul>
                    \${items.map((item) => {
                        const label = item.name;
                        if (label === '') {
                            log(item);
                        }
                        return label;
                    })}
                </ul>\`;
        }
    `;
    assert.match((await describing('tsjs', script, '(item) =>')) ?? '', LITERAL);
    assert.equal(await describing('tsjs', script, 'if (label'), undefined, 'there is code between the braces');
    assert.equal(await describing('tsjs', script, 'function list'), undefined);

    const kotlin = 'fun list(items: List<Item>) = """\n    <ul>\n    ${items.joinToString("") { item ->\n        log(item)\n        item.name\n    }}\n    </ul>\n"""';
    assert.match((await describing('kotlin', kotlin, 'items.joinToString')) ?? '', LITERAL);
    const python = 'def show(items):\n    return f"""\n        {[\n            item.price\n            for item in items\n        ]}\n    """';
    assert.match((await describing('python', python, '[… for item')) ?? '', LITERAL);
});

test('comment place: descriptions are not written behind a backslash', async () => {
    const python = `
        def total(items, base):
            result = base + \\
                sum([
                    item.price
                    for item in items
                ])
            for item in items:
                log(item)
            return result
    `;
    assert.match((await describing('python', python, '[')) ?? '', JOINED);
    assert.equal(await describing('python', python, 'for item in items'), undefined);
    assert.equal(await describing('python', python, 'def total'), undefined);
});

test('comment place: a description must not end up at another block', async () => {
    const script = `
        run(() => {
            a();
        }, () => { if (ready) {
            b();
        }
            c();
        }, items
            .map((item) => item.name)
            .filter((name) => name)
            .sort());
    `;
    assert.match((await describing('tsjs', script, 'if (ready)')) ?? '', SHARED);
    assert.match((await describing('tsjs', script, 'items.map()')) ?? '', SHARED);
    assert.equal(await describing('tsjs', script, '() =>'), undefined);

    const python = 'for item in [\n    entry\n    for entry in entries\n]:\n    show(item)\n    log(item)';
    assert.match((await describing('python', python, '[… for')) ?? '', SHARED);
    assert.equal(await describing('python', python, 'for item'), undefined);

    for (const [id, text, summary] of [
        ['java', 'enum Op {\n    PLUS {\n        int a;\n    }, MINUS {\n        int a;\n    }\n}', 'MINUS'],
        ['kotlin', 'val a = b {\n    c()\n} ?: when (d) {\n    1 -> 2\n    else -> 3\n}', 'when (d)'],
        ['cpp', 'void a() {\n    b();\n} void c() {\n    d();\n}', 'c('],
        ['rust', 'fn a() {\n    b();\n} fn c() {\n    d();\n}', 'fn c'],
    ] as const) {
        assert.match((await describing(id, text, summary)) ?? '', SHARED, id);
    }
});

test('comment place: only comments of C++ continue behind a backslash', () => {
    const lines = ['//  /\\', '// /  \\', 'if (a) {', '}'];
    const block = newBlock({ startLine: 2, endLine: 3, summary: 'if (a)', kind: 'CONTROL_FLOW' });
    assert.match(descriptionObstacle({ lines, language: languageOf('cpp') }, block, 2) ?? '', JOINED);
    for (const id of ['java', 'kotlin', 'rust', 'tsjs']) {
        assert.equal(descriptionObstacle({ lines, language: languageOf(id) }, block, 2), undefined, id);
    }
    assert.equal(descriptionObstacle({ lines: ['# /\\', 'if a:', '    b()'], language: languageOf('python') }, block, 1), undefined);
});

test('comment place: markers are put around whole macros and statements', () => {
    const lines = linesOf(`
        #define CHECK_ALL(x) \\
            do {             \\
                first(x);    \\
                second(x);   \\
            } while (0)

        int limit = 1;
        const char* text = R"(
            first
        )";
    `);
    const obstacle = (start: number, end: number): string | undefined => markerObstacle({ lines, language: languageOf('cpp') }, { start, end });
    assert.match(obstacle(2, 3) ?? '', JOINED);
    assert.match(obstacle(0, 3) ?? '', JOINED);
    assert.match(obstacle(4, 6) ?? '', JOINED);
    assert.equal(obstacle(0, 4), undefined);
    assert.equal(obstacle(6, 9), undefined);
    assert.match(obstacle(6, 7) ?? '', LITERAL);
    assert.match(obstacle(9, 9) ?? '', LITERAL);
});
