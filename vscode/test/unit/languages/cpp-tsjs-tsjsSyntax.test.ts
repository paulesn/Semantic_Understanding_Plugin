import assert from 'node:assert/strict';
import { test } from 'node:test';
import { canAppendComment } from '../../../src/core/split/inlineComments.ts';
import { tsjs } from '../../../src/languages/tsjs.ts';
import { findJsDoc, hasProse, jsDocFacts } from '../../../src/languages/tsjs/jsDocReader.ts';
import { joinWrappedCode, syntaxTreeOf } from '../../../src/languages/tsjs/syntax.ts';
import { parseSource, syntaxResolver } from '../paritySupport.ts';
import { linesOf } from '../textSupport.ts';

// region Text

test('tsjs: joins wrapped lists like a formatter would', () => {
    assert.equal(joinWrappedCode('f(\n    a,\n    b,\n)'), 'f(a, b)');
    assert.equal(joinWrappedCode('[\n    1,\n    2,\n]'), '[1, 2]');
    assert.equal(joinWrappedCode('f({\n    a,\n    b,\n}: Props)'), 'f({ a, b }: Props)');
    assert.equal(joinWrappedCode('a < b\n    && c > d'), 'a < b && c > d');
});

// endregion

// region Syntax tree

test('tsjs: operators do not bind more tightly than member accesses and calls', async () => {
    const nodesIn = async (code: string): Promise<string[]> => {
        const tree = syntaxTreeOf(await parseSource(tsjs, 'sample.ts', code));
        return tree.nodes
            .filter((node) => /^(?:await|binary|unary|call|member|non_null|subscript)_expression$/.test(node.type))
            .map((node) => `${node.type.replace('_expression', '')} ${tree.textOf(node)}`)
            .sort();
    };
    assert.deepEqual(await nodesIn('await load<User>(id);'), ['await await load<User>(id)', 'call load<User>(id)']);
    assert.deepEqual(await nodesIn('!a && -b.c!.d[0];'), [
        ...['binary !a && -b.c!.d[0]', 'member b.c', 'member b.c!.d', 'non_null b.c!', 'subscript b.c!.d[0]', 'unary !a'],
        'unary -b.c!.d[0]',
    ]);
    // Parentheses are respected
    assert.deepEqual(await nodesIn('(a && b)!.c;'), ['binary a && b', 'member (a && b)!.c', 'non_null (a && b)!']);

    const tree = syntaxTreeOf(await parseSource(tsjs, 'sample.ts', 'x = a && await b!.c<T>(1).d;'));
    for (const node of tree.nodes) {
        assert.ok(node.parent === undefined || node.parent.children.includes(node));
        assert.ok(node.children.every((child) => child.parent === node && child.start >= node.start && child.end <= node.end));
    }
});

// endregion

// region JSDoc

test('tsjs: reads parameters, results, and errors', () => {
    const facts = jsDocFacts(
        linesOf(`
            /**
             * Loads a user.
             *
             * @param id - Primary key
             * @param {number} [options.limit=10] - Page size,
             *   at most 100
             * @arg {string} locale BCP 47 tag
             * @returns {Promise<{ id: string }>} the user
             * @throws {NotFoundError} when there is none
             */
        `),
    );
    assert.deepEqual(facts, [
        'Parameter id: Primary key',
        'Parameter options.limit: Page size, at most 100',
        'Parameter locale: BCP 47 tag',
        'Returns the user',
        'Throws NotFoundError: when there is none',
    ]);
});

test('tsjs: mentions types only without a text', () => {
    const facts = jsDocFacts(
        linesOf(`
            /**
             * @param {string} id
             * @param name
             * @return {Promise<void>}
             * @exception {RangeError}
             */
        `),
    );
    assert.deepEqual(facts, ['Parameter id: string', 'Parameter name', 'Returns Promise<void>', 'Throws RangeError']);
});

test('tsjs: skips other and incomplete tags', () => {
    const facts = jsDocFacts(
        linesOf(`
            /**
             * @example
             * load('a');
             * @template T
             * @param
             * @returns {@link User} or null
             * @throws if the file is locked
             * @throws
             */
        `),
    );
    assert.deepEqual(facts, ['Returns User or null', 'Throws if the file is locked']);
    assert.deepEqual(jsDocFacts(['/** Only prose with user@example.com. */']), []);
    assert.deepEqual(jsDocFacts(['/** @returns {unbalanced */']), ['Returns {unbalanced']);
    assert.deepEqual(jsDocFacts(['/** @returns the size */']), ['Returns the size']);
});

test('tsjs: tells prose from tags', () => {
    const cases: [string, boolean][] = [
        ['/** Loads. */', true],
        ['/**\n * Loads.\n * @returns x\n */', true],
        ['/** @returns x */', false],
        ['/**\n *\n * @returns x\n */', false],
        ['/** */', false],
    ];
    for (const [comment, expected] of cases) {
        assert.equal(hasProse(comment.split('\n')), expected, comment);
    }
});

test('tsjs: finds the JSDoc of a declaration', () => {
    const find = (source: string, startLine: number, keywordLine = startLine) => findJsDoc(source.split('\n'), startLine, keywordLine);
    assert.deepEqual(find('/**\n * Doc.\n */\nfoo() {', 3), { start: 0, end: 2 });
    assert.deepEqual(find('/** Doc. */ foo() {', 0), { start: 0, end: 0 });
    // Comments may follow
    assert.deepEqual(find('/** @internal */\n// note\nfoo() {', 2), { start: 0, end: 0 });
    assert.deepEqual(find('/** Doc. */\n/* istanbul ignore next */\nfoo() {', 2), { start: 0, end: 0 });
    // Between decorators
    assert.deepEqual(find('@dec()\n/** Doc. */\nfoo() {', 0, 2), { start: 1, end: 1 });

    assert.equal(find('/** File overview. */\n\nfoo() {', 2), undefined);
    assert.equal(find('/* Doc. */\nfoo() {', 1), undefined);
    assert.equal(find('let a; /** trailing */\nfoo() {', 1), undefined);
    assert.equal(find('foo() {', 0), undefined);
});

// endregion

// region Comment syntax

/** Checks which comments may be written at the `|` in `source`. */
async function assertSyntax(source: string, linePrefix: string): Promise<void> {
    const offset = Math.max(source.indexOf('|'), 0);
    for (const fileName of ['sample.tsx', 'sample.jsx', 'sample.js']) {
        const parsed = await parseSource(tsjs, fileName, source.replace('|', ''));
        assert.equal(tsjs.commentSyntaxAt?.(parsed, offset).linePrefix, linePrefix, `${fileName}: ${source}`);
    }
}

const JSX_POSITIONS: Readonly<Record<string, readonly string[]>> = {
    'between tags': [
        'const a = <div>|<b/></div>;',
        'const a = <div>\n    |<b/>\n</div>;',
        'const a = <div>\n    text |more\n</div>;',
        'const a = <div>\n    |{value}\n</div>;',
        'const a = <div>\n    {value}|\n</div>;',
        'const a = <div>|\n    {value}\n</div>;',
        'const a = <div>\n    <b/>\n|</div>;',
        'const a = <div>\n\n|\n\n</div>;',
    ],
    'between fragment tags': ['const a = <>\n    |<b/>\n</>;', 'const a = <>\n    <b/>\n|</>;'],
    'in nested elements': [
        'const a = <ul>{items.map(item => (\n    <li>\n        |<b/>\n    </li>\n))}</ul>;',
        'const a = <Foo icon={<i>\n    |<b/>\n</i>}></Foo>;',
        'const a = <div>{ok && (\n    <b>\n        |text\n    </b>\n)}</div>;',
    ],
    'in unclosed elements': ['const a = <div>\n    |<b/>\n'],
};

const CODE_POSITIONS: Readonly<Record<string, readonly string[]>> = {
    'around elements': [
        'const a = |<><b/></>;',
        'const a = <><b/></>|;',
        'const a = <ul>{items.map(item => (\n    |<li/>\n))}</ul>;',
        '|const a = <div></div>;',
        'const a = |<div></div>;',
        'return (\n    |<div/>\n);',
        'const a = <div></div>;\n|',
        '',
    ],
    'in tags and attributes': [
        'const a = <div |className="x"></div>;',
        'const a = <div\n    |title="x"\n></div>;',
        'const a = <div title="x|y"></div>;',
        'const a = <div onClick={() => {\n    |run();\n}}></div>;',
        'const a = <Foo {...|rest}></Foo>;',
        'const a = <Foo icon={|<b/>}></Foo>;',
        'const a = <div></|div>;',
        'const a = <div\n    |',
    ],
    'in embedded expressions': [
        'const a = <div>{|value}</div>;',
        'const a = <div>{\n    |value\n}</div>;',
        'const a = <div>{ok && |<b/>}</div>;',
        'const a = <div>{ok && (\n    |<b/>\n)}</div>;',
    ],
    'after an unclosed element': ['const a = <div>;\nfunction f() {\n    |run();\n}'],
};

for (const [place, sources] of Object.entries(JSX_POSITIONS)) {
    test(`tsjs: comments ${place} are JSX comments`, async () => {
        await Promise.all(sources.map((source) => assertSyntax(source, '{/*')));
    });
}

for (const [place, sources] of Object.entries(CODE_POSITIONS)) {
    test(`tsjs: comments ${place} are line comments`, async () => {
        await Promise.all(sources.map((source) => assertSyntax(source, '//')));
    });
}

test('tsjs: comments in the middle of text are refused', async () => {
    const source = await parseSource(tsjs, 'page.tsx', 'const page = <p>\n    Two words\n    or more\n</p>;');
    const canAppend = source.lines.map((_text, line) => canAppendComment(source, line, tsjs.commentSyntax, syntaxResolver(tsjs, source)));
    assert.deepEqual(canAppend, [true, false, true, true]);
});

// endregion
