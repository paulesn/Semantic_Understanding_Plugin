import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mergeBlocks, splitSummaryAndDescription } from '../../../src/core/blocks/merger.ts';
import { isTwoLineCard, kindFromTag, newBlock, type SemanticBlockKind } from '../../../src/core/blocks/models.ts';

test('merger: splits comment lines into summary and description', () => {
    assert.deepEqual(splitSummaryAndDescription(['  Parses incoming payload  ', '', '  Validates checksum. ', '  Returns error on mismatch. ']), {
        summary: 'Parses incoming payload',
        description: 'Validates checksum.\nReturns error on mismatch.',
    });
});

test('merger: returns empty strings for blank comments', () => {
    assert.deepEqual(splitSummaryAndDescription(['  ', '']), { summary: '', description: '' });
});

test('merger: prefers the comment-delimited block when start and end lines match', () => {
    const step = newBlock({ startLine: 2, endLine: 10, summary: 'Custom step summary', description: 'Detailed step info', kind: 'STEP' });
    const overlapping = newBlock({ startLine: 2, endLine: 10, summary: 'if cond', kind: 'CONTROL_FLOW', hasExplicitDescription: false });
    const separate = newBlock({ startLine: 12, endLine: 20, summary: 'fn helper(...)', kind: 'FUNCTION', hasExplicitDescription: false });
    assert.deepEqual(mergeBlocks([step], [overlapping, separate]), [step, separate]);
});

test('merger: orders blocks by start line, enclosing blocks first', () => {
    const block = (startLine: number, endLine: number) => newBlock({ startLine, endLine, summary: '', kind: 'STEP' });
    assert.deepEqual(
        mergeBlocks([block(3, 5)], [block(3, 9), block(0, 2)]).map(({ startLine, endLine }) => [startLine, endLine]),
        [[0, 2], [3, 9], [3, 5]],
    );
});

test('models: two-line cards need a structural block with a header', () => {
    const card = (kind: SemanticBlockKind, header?: string) =>
        isTwoLineCard(newBlock({ startLine: 0, endLine: 5, summary: 'x', kind, ...(header !== undefined && { header }) }));
    assert.equal(card('FUNCTION', 'fn validate()'), true);
    assert.equal(card('TYPE', 'struct Config'), true);
    assert.equal(card('IMPL', 'impl Parser'), true);
    assert.equal(card('FUNCTION'), false);
    assert.equal(card('FUNCTION', ' '), false);
    assert.equal(card('CONTROL_FLOW', 'if err'), false);
});

test('models: unknown tags fall back to STEP', () => {
    assert.deepEqual([' io ', 'Control_Flow', 'constructor', undefined].map(kindFromTag), ['IO', 'CONTROL_FLOW', 'STEP', 'STEP']);
});
