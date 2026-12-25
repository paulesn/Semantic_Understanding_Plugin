import assert from 'node:assert/strict';
import { test } from 'node:test';
import { extractCommentsInside, extractLeadingComments, type ExtractedComments } from '../../../src/core/lang/blockDocComments.ts';
import { type CommentSyntax, JVM_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { assertFast, linesOf } from '../textSupport.ts';

function leadingComments(lines: readonly string[], elementStartLine: number, syntax?: CommentSyntax): ExtractedComments {
    return extractLeadingComments(lines, elementStartLine, lines.length - 1, syntax);
}

test('blockDocComments: doc comment above an element with annotations between', () => {
    const lines = linesOf(`
        /**
         * Computes the shipping cost.
         */
        @Deprecated("use v2")
        public int computeCost() {
            return 0;
        }
    `);
    assert.deepEqual(leadingComments(lines, 4), { lines: ['Computes the shipping cost.'], firstCommentLine: 0 });
});

test('blockDocComments: doc comment behind the annotations of an element', () => {
    const lines = linesOf(`
        @Deprecated

        /**
         * Computes the shipping cost.
         * @return the cost
         */
        int computeCost() {
        }
    `);
    assert.deepEqual(leadingComments(lines, 0), { lines: ['Computes the shipping cost.'], firstCommentLine: 2 });
});

test('blockDocComments: ignores plain block comments', () => {
    const lines = linesOf(`
        /* Just an internal note */
        fun helper() {
            println("hi")
        }
    `);
    assert.deepEqual(leadingComments(lines, 1), { lines: [] });
});

test('blockDocComments: comments below a step marker describe the step only', () => {
    const lines = linesOf(`
        // @step: Validate
        // Rejects expired tokens.
        if (expired) {
            return;
        }
    `);
    assert.deepEqual(leadingComments(lines, 2).lines, []);
});

test('blockDocComments: skips directives, separators, and region markers', () => {
    const lines = linesOf(`
        // Unrelated
        // region Helpers
        // ---------------
        // Formats a price.
        // eslint-disable-next-line max-lines-per-function
        function format() {
        }
    `);
    assert.deepEqual(leadingComments(lines, 5), { lines: ['Formats a price.'], firstCommentLine: 3 });
});

test('blockDocComments: looks past directives for the code below', () => {
    for (const directives of [['// prettier-ignore'], ['/* istanbul ignore next */', '// @ts-ignore', '@Input()']]) {
        for (const comment of ['/** Formats a price. */', '// Formats a price.']) {
            const lines = [comment, ...directives, 'function format() {', '}'];
            const startLine = 1 + directives.filter((line) => !line.startsWith('@')).length;
            assert.deepEqual(leadingComments(lines, startLine), { lines: ['Formats a price.'], firstCommentLine: 0 }, comment);
        }
    }
    const fileComment = ['/** Formats prices. */', '/* eslint-disable no-console */', 'function format() {', '}'];
    assert.deepEqual(leadingComments(fileComment, 2).lines, []);
});

test('blockDocComments: understands Doxygen styles', () => {
    assert.deepEqual(leadingComments(['/// Parses.', 'int parse() {', '}'], 1).lines, ['Parses.']);
    assert.deepEqual(leadingComments(['/*! Parses. */', 'int parse() {', '}'], 1).lines, ['Parses.']);
});

test('blockDocComments: does not borrow the doc of an earlier declaration', () => {
    const lines = linesOf(`
        /** Number of retries. */
        int retries; /* tuned */
        void run() {
        }
    `);
    assert.deepEqual(leadingComments(lines, 2).lines, []);
});

test('blockDocComments: does not borrow the doc of an annotated declaration around', () => {
    const lines = linesOf(`
        /** Subtracts. */
        @Deprecated MINUS("-") {
            @Override
            int apply() {
            }
        }
    `);
    assert.deepEqual(leadingComments(lines, 2).lines, []);
    assert.deepEqual(leadingComments(lines, 1).lines, ['Subtracts.']);
});

test('blockDocComments: removes inline markup from doc comments only', () => {
    const doc = ['/**', ' * Loads {@code List<Row>}.', ' * <p>', ' * <b>Never</b> null.', ' */', 'void a() {', '}'];
    assert.deepEqual(leadingComments(doc, 5).lines, ['Loads List<Row>.', 'Never null.']);
    assert.deepEqual(leadingComments(['// Renders <b>x</b>', 'void a() {', '}'], 1).lines, ['Renders <b>x</b>']);
});

test('blockDocComments: comments inside of bodies are read', () => {
    const lines = ['} catch (E e) {', '    // Retry once', '    // with a delay', '    retry();', '}'];
    assert.deepEqual(extractCommentsInside(lines, 1, 4), { prose: ['Retry once', 'with a delay'], lines: { start: 1, end: 2 } });
    assert.equal(extractCommentsInside(lines, 3, 4), undefined);
    assert.equal(extractCommentsInside(['{', '// @step: X', '}'], 1, 2), undefined);
});

test('blockDocComments: separators and directives inside of bodies are skipped', () => {
    const lines = ['{', '// -----', '// Retry once', '// NOPMD', '// with a delay', '// -----', '// @end', '}'];
    assert.deepEqual(extractCommentsInside(lines, 1, 7), { prose: ['Retry once', '', 'with a delay'], lines: { start: 2, end: 4 } });
    assert.equal(extractCommentsInside(['{', '// -----', '//', '}'], 1, 3), undefined);
});

test('blockDocComments: decorative lines of doc comments are skipped', () => {
    const banner = linesOf(`
        /*******************
         * Parses the input.
         * ----
         * // e.g. 1 + 2
         * **Never** fails.
         ******************/
        f() {
        }
    `);
    assert.deepEqual(leadingComments(banner, 6), {
        lines: ['Parses the input.', '// e.g. 1 + 2', '**Never** fails.'],
        firstCommentLine: 0,
    });
    assert.deepEqual(leadingComments(['/** **Never** fails.', '**Always** fast. ***/', 'f() {', '}'], 2).lines, [
        '**Never** fails.',
        '**Always** fast.',
    ]);
    assert.deepEqual(leadingComments(['/*************/', 'f() {', '}'], 1), { lines: [] });
    assert.deepEqual(leadingComments(['/**/', 'f() {', '}'], 1), { lines: [] });
});

test('blockDocComments: code behind a doc comment is not part of it', () => {
    assert.deepEqual(leadingComments(['/** Parses. */ int parse() {', '    return 1;', '}'], 0).lines, ['Parses.']);
});

test('blockDocComments: comment openers inside of a doc comment are text unless comments can be nested', () => {
    const lines = ['/**', ' * Handles /api/* requests.', ' */', 'handle() {', '}'];
    assert.deepEqual(leadingComments(lines, 3), { lines: ['Handles /api/* requests.'], firstCommentLine: 0 });
    assert.deepEqual(leadingComments(lines, 3, JVM_STYLE), { lines: [] });

    const nested = ['/**', ' * Runs', ' * /* the', ' * body */', ' * once.', ' */', 'run() {', '}'];
    assert.deepEqual(leadingComments(nested, 6, JVM_STYLE).lines, ['Runs', '/* the', 'body */', 'once.']);
    assert.deepEqual(leadingComments(nested, 0, JVM_STYLE).lines, ['Runs', '/* the', 'body */', 'once.']);
    assert.deepEqual(leadingComments(['/* a /** b */', ' */', 'run() {', '}'], 2, JVM_STYLE), { lines: [] });
});

test('blockDocComments: long comments take no longer than their length requires', () => {
    const lines = [...Array<string>(1_000_000).fill('// a'), 'b() {', '}'];
    assertFast(() => leadingComments(lines, 1_000_000));
});
