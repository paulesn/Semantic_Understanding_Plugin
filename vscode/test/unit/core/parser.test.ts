import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import { parseVirtualBlocks } from '../../../src/core/blocks/parser.ts';
import { C_STYLE, type CommentSyntax, HASH_STYLE, JS_STYLE, JSX_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { SourceText } from '../../../src/core/source.ts';
import { trimIndent } from '../textSupport.ts';

function parse(code: string, syntax: CommentSyntax = C_STYLE, includeRegions = true): SemanticBlock[] {
    return parseVirtualBlocks(new SourceText(trimIndent(code)), syntax, includeRegions);
}

const rangeOf = (block: SemanticBlock | undefined) => [block?.startLine, block?.endLine];

test('parser: basic step with a contiguous description', () => {
    const blocks = parse(`
        fn process() {
            // @step: Validate incoming header
            // Checks protocol version and auth token.
            // Rejects malformed payloads early.
            let ok = true;
            // @end
        }
    `);
    assert.equal(blocks.length, 1);
    assert.deepEqual(rangeOf(blocks[0]), [1, 5]);
    assert.equal(blocks[0]?.summary, 'Validate incoming header');
    assert.equal(blocks[0]?.description, 'Checks protocol version and auth token.\nRejects malformed payloads early.');
    assert.equal(blocks[0]?.kind, 'STEP');
    assert.equal(blocks[0]?.depth, 0);
});

test('parser: kind tags and explicit desc tags', () => {
    const blocks = parse(`
        // @step(validation): Check bounds
        // @desc: Ensures index stays within slice length.
        let x = 1;
        // @end
        // @step(unknown_tag): Fallback kind
        let y = 2;
        // @end
    `);
    assert.deepEqual(blocks.map((block) => [block.kind, block.summary]), [['VALIDATION', 'Check bounds'], ['STEP', 'Fallback kind']]);
    assert.equal(blocks[0]?.description, 'Ensures index stays within slice length.');
});

test('parser: nested steps with accurate depth', () => {
    const blocks = parse(`
        // @step(io): Outer request flow
        // @step(transform): Parse JSON body
        let body = "{}";
        // @end
        // @step(error): Map error status
        let err = 0;
        // @end
        // @end
    `);
    assert.deepEqual(blocks.map((block) => [block.summary, block.depth, ...rangeOf(block)]), [
        ['Outer request flow', 0, 0, 7],
        ['Parse JSON body', 1, 1, 3],
        ['Map error status', 1, 4, 6],
    ]);
});

test('parser: region and endregion when enabled', () => {
    const code = '// region Helper utilities\nfn helper() {}\n// endregion';
    assert.deepEqual(parse(code).map((block) => [block.kind, block.summary]), [['REGION', 'Helper utilities']]);
    assert.deepEqual(parse(code, C_STYLE, false), []);
});

test('parser: ignores unclosed blocks and unmatched end markers', () => {
    assert.deepEqual(parse('// @end\n// @step: Unclosed step\nlet a = 1;'), []);
});

test('parser: closing an outer block drops openers that lost their end marker', () => {
    const blocks = parse('// region Outer\n// @step: Lost\na();\n// endregion\n// @end');
    assert.deepEqual(blocks.map((block) => [block.summary, ...rangeOf(block)]), [['Outer', 0, 3]]);
});

test('parser: CRLF line endings', () => {
    const blocks = parseVirtualBlocks(new SourceText('// @step(io): Read file\r\n// Reads config.\r\nlet f = 1;\r\n// @end\r\n'), C_STYLE);
    assert.deepEqual(blocks.map((block) => [block.summary, block.description, block.kind]), [['Read file', 'Reads config.', 'IO']]);
});

test('parser: Python hash comments', () => {
    const blocks = parse(
        `
        def load():
            # @step(resource): Open config stream
            # Reads UTF-8 YAML from disk.
            data = read()
            # @end
        `,
        HASH_STYLE,
    );
    assert.deepEqual(blocks.map((block) => [block.kind, block.summary, block.description, ...rangeOf(block)]), [
        ['RESOURCE', 'Open config stream', 'Reads UTF-8 YAML from disk.', 1, 4],
    ]);
});

test('parser: JSX comments', () => {
    const blocks = parse(
        `
        <div>
            {/* @step(dsl): Navigation header */}
            {/* Renders top-level links and search bar. */}
            <Header />
            {/* @end */}
        </div>
        `,
        JSX_STYLE,
    );
    assert.deepEqual(blocks.map((block) => [block.kind, block.summary, block.description]), [
        ['DSL', 'Navigation header', 'Renders top-level links and search bar.'],
    ]);
});

test('parser: slash and JSX markers side by side in one TSX file', () => {
    const blocks = parse(
        `
        // @step: Load user
        const user = useUser();
        // @end
        return (
          <main>
            {/* @step(dsl): Navigation */}
            {/* Links and search. */}
            <Nav />
            {/* @end */}
          </main>
        );
        `,
        JS_STYLE,
    );
    assert.deepEqual(blocks.map((block) => [block.summary, ...rangeOf(block)]), [['Load user', 0, 2], ['Navigation', 5, 8]]);
    assert.equal(blocks[1]?.description, 'Links and search.');
});

test('parser: hash and VS Code style region markers', () => {
    assert.deepEqual(parse('#region Setup\nx = 1\n#endregion', HASH_STYLE).map((block) => block.summary), ['Setup']);
    assert.deepEqual(parse('//#region Setup\nlet x = 1;\n//#endregion', JS_STYLE).map((block) => block.summary), ['Setup']);
});

test('parser: a description stops at tool directives, doc comments, and code', () => {
    const descriptionOf = (lines: readonly string[], syntax = C_STYLE): string | undefined => {
        const marker = syntax.linePrefix;
        const code = [`${marker} @step: Prepare`, `${marker} First detail.`, ...lines, `${marker} @end`].join('\n');
        return parse(code, syntax)[0]?.description;
    };
    assert.equal(descriptionOf(['// eslint-disable-next-line', '// not part of it', 'run();']), 'First detail.');
    assert.equal(descriptionOf(['/// Documents the helper.', 'fn helper() {}']), 'First detail.');
    assert.equal(descriptionOf(['/** Documents the helper. */', 'void helper();']), 'First detail.');
    assert.equal(descriptionOf(['run();', '// later comment']), 'First detail.');
    assert.equal(descriptionOf(['# noqa: E501', 'x = 1'], HASH_STYLE), 'First detail.');
    assert.equal(descriptionOf(['//', '// Second detail.', 'run();']), 'First detail.\nSecond detail.');
});

test('parser: ignores markers inside multi-line strings and block comments', () => {
    assert.deepEqual(parse("example = '''\n# @step: Not a step\n# @end\n'''", HASH_STYLE), []);
    assert.deepEqual(parse('/*\n// @step: Disabled\n// @end\n*/'), []);
});
