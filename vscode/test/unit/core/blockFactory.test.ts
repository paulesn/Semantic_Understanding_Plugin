import assert from 'node:assert/strict';
import { test } from 'node:test';
import { type LineRange, newBlock, type SemanticBlock } from '../../../src/core/blocks/models.ts';
import { bodyIndent, compactLabel, createBlock, describeFromInside } from '../../../src/core/lang/blockFactory.ts';
import { RUST_STYLE } from '../../../src/core/lang/commentSyntax.ts';

test('blockFactory: clipped labels do not end in a space', () => {
    assert.equal(compactLabel('a  &&\n  b', 5), 'a &&');
    assert.equal(compactLabel(' a &&\n  b ', 6), 'a && b');
    assert.equal(compactLabel('  ', 5), '...');
    assert.equal(compactLabel(undefined, 5, 'none'), 'none');
});

test('blockFactory: records where a description below attributes is', () => {
    const docLines = (lines: readonly string[], firstCommentLine: number): LineRange | undefined =>
        createBlock(lines, {
            startLine: 0,
            endLine: lines.length - 1,
            kind: 'FUNCTION',
            fallbackSummary: 'add',
            template: 'DOC_COMMENT',
            syntax: RUST_STYLE,
            comments: () => ({ lines: ['Adds.'], firstCommentLine }),
        })?.docLines;
    assert.deepEqual(docLines(['#[inline]', '/// Adds.', '/// Never overflows.', 'fn add() {', '}'], 1), { start: 1, end: 2 });
    assert.deepEqual(docLines(['@Input()', '/**', ' * Adds.', ' */', 'add() {', '}'], 1), { start: 1, end: 3 });
    assert.deepEqual(docLines(['#[inline]', '/** Adds /* a', ' * and */ b. */', 'fn add() {', '}'], 1), { start: 1, end: 2 });
    assert.equal(docLines(['/// Adds.', 'fn add() {', '}'], 0), undefined);
});

test('blockFactory: attaches the comments above a block', () => {
    const lines = ['// Adds.', '// Never overflows.', 'fn add() {', '}'];
    const spec = { startLine: 2, endLine: 3, kind: 'FUNCTION', fallbackSummary: 'fn add(...)', template: 'DOC_COMMENT' } as const;
    const annotations = [{ compact: '#[cfg(...)]', full: '#[cfg(feature = "long name")]' }];
    const block = createBlock(lines, { ...spec, header: 'fn add()', symbolName: 'add', annotations, details: ['Fact'] });
    assert.deepEqual(block, {
        startLine: 0,
        endLine: 3,
        summary: 'Adds.',
        description: 'Never overflows.',
        kind: 'FUNCTION',
        depth: 0,
        hasExplicitDescription: true,
        annotationTargetLine: 2,
        commentTemplate: 'DOC_COMMENT',
        badges: ['#[cfg(...)]'],
        rawAnnotations: ['#[cfg(feature = "long name")]'],
        header: 'fn add()',
        symbolName: 'add',
        freshness: 'UNKNOWN',
        isDescribable: true,
        details: ['Fact'],
    });
    const undescribed = createBlock(lines.slice(2), { ...spec, startLine: 0, endLine: 1 });
    assert.equal(undescribed?.summary, 'fn add(...)');
    assert.equal(undescribed?.hasExplicitDescription, false);
    assert.equal(createBlock(lines, { ...spec, endLine: 2 }), undefined);
});

test('blockFactory: indents comments inside of bodies like the first statement', () => {
    assert.equal(bodyIndent(['if x {', '', '  a();', '}'], 0, 1, 3), '  ');
    assert.equal(bodyIndent(['  if x {', '  }'], 0, 1, 1), '      ');
    assert.equal(bodyIndent(['\tif x {', '\t}'], 0, 1, 1), '\t\t');
});

test('blockFactory: a comment inside describes the block below it or else the one around it', () => {
    const nested = { ...block(2, 3, 'if'), startLine: 1, summary: 'Retries.' };
    assert.deepEqual(describe('} catch {|// Retries.|if (a) {|}|}', clause(4), nested), ['catch', 'Retries.']);
    assert.deepEqual(describe('} catch {|// Retries.||if (a) {|}|}', clause(5), block(3, 4, 'if')), ['Retries.', 'if']);
    assert.deepEqual(describe('} catch {|// Retries.|b();|if (a) {|}|}', clause(5), block(3, 4, 'if')), ['Retries.', 'if']);

    const [described] = describeFromInside([clause(5)], ['} catch {', '// -----', '// Retries.', '// Once.', '', '}']);
    assert.equal(described?.description, 'Once.');
    assert.deepEqual(described.docLines, { start: 2, end: 3 });
    assert.ok(described.hasExplicitDescription);
});

test('blockFactory: a comment inside describes only one of several blocks opened on the same line', () => {
    assert.deepEqual(describe('} catch { run(() -> {|// Runs.|a();|});|}', clause(4), clause(3)), ['Runs.', 'catch']);
});

test('blockFactory: blocks sharing the place for their comment with other code cannot be described', () => {
    const describable = (lines: string, ...blocks: SemanticBlock[]): boolean[] =>
        describeFromInside(blocks, lines.split('|')).map(({ isDescribable }) => isDescribable);
    assert.deepEqual(describable('for (;;) if (a) {|b();|}|c();', block(0, 3, 'for'), block(0, 2, 'if')), [true, false]);
    assert.deepEqual(describable('}, items|.map(a)|.filter(b));', block(0, 2, 'items.map()')), [false]);
    assert.deepEqual(describable('} catch { run(() -> {|a();|});|}', clause(3), clause(2)), [true, false]);
    assert.deepEqual(describable('} catch {|if (a) {|}|}', clause(3), block(1, 2, 'if')), [true, true]);
});

test('blockFactory: a blank line separates a description from the block or comment below it', () => {
    const suffix = (lines: string, ...nested: SemanticBlock[]): string | undefined =>
        describeFromInside([clause(4), ...nested], lines.split('|'))[0]?.insertionSuffix;
    assert.equal(suffix('} catch {|if (a) {|}|b();|}', block(1, 2, 'if')), '\n');
    assert.equal(suffix('} catch {|#[allow(a)]|let b = unsafe {|}|}', block(2, 3, 'unsafe')), '\n');
    assert.equal(suffix('} catch {|#[allow(a)]|// noinspection A|let b = unsafe {|}', block(3, 4, 'unsafe')), '\n');
    assert.equal(suffix('} catch {|/* Note */|b();|c();|}'), '\n');
    assert.equal(suffix('} catch {|// @step: A|b();|// @end|}'), '\n');
    assert.equal(suffix('} catch {|b();|if (a) {|}|}', block(2, 3, 'if')), undefined);
    assert.equal(suffix('} catch {||if (a) {|}|}', block(2, 3, 'if')), undefined);
});

/** Summaries of `blocks` after reading the comments in `lines`, which are separated by `|`. */
function describe(lines: string, ...blocks: SemanticBlock[]): string[] {
    return describeFromInside(blocks, lines.split('|')).map(({ summary }) => summary);
}

function clause(endLine: number): SemanticBlock {
    return { ...block(0, endLine, 'catch'), insertionLine: 1 };
}

function block(startLine: number, endLine: number, summary: string): SemanticBlock {
    return newBlock({ startLine, endLine, summary, kind: 'CONTROL_FLOW', hasExplicitDescription: false });
}
