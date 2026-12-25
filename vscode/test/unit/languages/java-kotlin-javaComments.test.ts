import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { ExtractedComments } from '../../../src/core/lang/blockDocComments.ts';
import { commentsAbove, isFallThroughRemark, javadoc } from '../../../src/languages/java/comments.ts';
import { linesOf } from '../textSupport.ts';

/** Comments above the last line of `source`. */
function above(source: string): ExtractedComments {
    const lines = linesOf(source);
    return commentsAbove(lines, lines.length - 1);
}

test('java: contiguous line comments are read', () => {
    assert.deepEqual(
        above(`
            // Unrelated

            // First
            // Second
            if (x) {
        `),
        { lines: ['First', 'Second'], firstCommentLine: 2 },
    );
});

test('java: comments end at markers, and tool directives are skipped', () => {
    assert.deepEqual(
        above(`
            // region Accessors
            // Returns the name
            //noinspection unchecked
            String name() {
        `),
        { lines: ['Returns the name'], firstCommentLine: 1 },
    );
    assert.deepEqual(above('/// Runs fast.\n/// @return nothing\nvoid foo() {').lines, ['Runs fast.']);
    for (const comment of ['// endregion', '//@end', '//noinspection unchecked', '// language=SQL', '// @formatter:off']) {
        assert.equal(above(`${comment}\nvoid foo() {`).firstCommentLine, undefined, comment);
    }
});

test('java: decorative separators are skipped', () => {
    assert.deepEqual(above('///////////////\n// Lifecycle\n///////////////\nvoid foo() {').lines, ['Lifecycle']);
    assert.equal(above('// -----------\nvoid foo() {').firstCommentLine, undefined);
});

test('java: the description of a step belongs to the step', () => {
    assert.equal(above('// @step: Load the customer\n// Fails for unknown ids.\ntry {').firstCommentLine, undefined);
    assert.equal(above('// @desc: Fails for unknown ids.\ntry {').firstCommentLine, undefined);
});

test('java: doc comments above annotated code are read', () => {
    assert.deepEqual(
        above(`
            /**
             * Sorts by price.
             * Ties keep their order.
             */
            @VisibleForTesting
            static final Comparator<Item> BY_PRICE = new Comparator<>() {
        `),
        { lines: ['Sorts by price.', 'Ties keep their order.'], firstCommentLine: 0 },
    );
});

test('java: plain and trailing block comments are ignored', () => {
    assert.equal(above('/* plain */\nif (x) {').firstCommentLine, undefined);
    assert.equal(
        above(`
            /** Describes the class. */
            class A {
                int x; /* trailing */
                void foo() {
        `).firstCommentLine,
        undefined,
    );
});

test('java: only the prose of a Javadoc comment describes', () => {
    assert.deepEqual(javadoc('/** Foo. */', 7), { lines: ['Foo.'], firstCommentLine: 7 });
    assert.equal(javadoc('/**\n * @param x the x\n */', 7).firstCommentLine, undefined);
    assert.equal(javadoc('/** {@inheritDoc} */', 7).firstCommentLine, undefined);
    assert.deepEqual(javadoc('/// Adds numbers.\n    ///\n    /// Overflow wraps.\n    /// @return the sum', 7).lines, [
        'Adds numbers.',
        'Overflow wraps.',
    ]);
});

test('java: inherited documentation is no description', () => {
    assert.equal(above('/** {@inheritDoc} */\nvoid foo() {').firstCommentLine, undefined);
    assert.equal(above('/// {@inheritDoc}\nvoid foo() {').firstCommentLine, undefined);
    assert.deepEqual(above('/**\n * {@inheritDoc}\n * Runs fast.\n */\n@A\nvoid foo() {').lines, ['Runs fast.']);
});

test('java: fall-through remarks are recognized', () => {
    const isRemark = (comment: string): boolean => isFallThroughRemark(commentsAbove([comment, 'case 2:'], 1));
    assert.ok(isRemark('// fall through'));
    assert.ok(isRemark('//$FALL-THROUGH$'));
    assert.ok(isRemark('// falls through to the default'));
    assert.ok(!isRemark('// Handles waterfalls'));
});
