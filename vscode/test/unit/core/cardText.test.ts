import assert from 'node:assert/strict';
import { test } from 'node:test';
import { clipToWidth, computeIndentColumns, splitHeaderAroundSymbol, wrapCommentLines } from '../../../src/core/ui/cardText.ts';

const measure = (text: string): number => text.length * 8;

test('cardText: computes the indentation for spaces and tabs', () => {
    assert.equal(computeIndentColumns('fn main() {', 4), 0);
    assert.equal(computeIndentColumns('    if ready {', 4), 4);
    assert.equal(computeIndentColumns('\t\treturn true;', 4), 8);
    assert.equal(computeIndentColumns('  \tfoo()', 4), 6);
});

test('cardText: splits a header around whole words', () => {
    assert.deepEqual(splitHeaderAroundSymbol('public boolean saveOrder(Order order)', 'saveOrder'), {
        prefix: 'public boolean ',
        symbol: 'saveOrder',
        suffix: '(Order order)',
    });
    assert.deepEqual(splitHeaderAroundSymbol('pub fn find(dir: &Path) -> Vec<PathBuf>', 'find'), {
        prefix: 'pub fn ',
        symbol: 'find',
        suffix: '(dir: &Path) -> Vec<PathBuf>',
    });
    assert.deepEqual(splitHeaderAroundSymbol('fn fn_helper()', 'helper'), { prefix: 'fn fn_helper()', symbol: '', suffix: '' });
    assert.deepEqual(splitHeaderAroundSymbol('fn load_all(all: X)', 'all'), { prefix: 'fn load_all(', symbol: 'all', suffix: ': X)' });
    assert.deepEqual(splitHeaderAroundSymbol('bool operator==(X)', 'operator=='), { prefix: 'bool ', symbol: 'operator==', suffix: '(X)' });
    assert.deepEqual(splitHeaderAroundSymbol('impl X', undefined), { prefix: 'impl X', symbol: '', suffix: '' });
});

test('cardText: a single line is clipped', () => {
    const text = { summary: 'Validates incoming request payload', description: 'Checks signatures.', isDescribed: true };
    assert.deepEqual(wrapCommentLines(text, 1, 200, measure), ['Validates incoming reque…']);
});

test('cardText: several lines include the description', () => {
    const text = {
        summary: 'Validates incoming request.',
        description: 'Checks HMAC signature.\nRejects expired tokens.\nLogs audit trail.',
        isDescribed: true,
    };
    assert.deepEqual(wrapCommentLines(text, 3, 400, measure), [
        'Validates incoming request.',
        'Checks HMAC signature.',
        'Rejects expired tokens. …',
    ]);
    assert.deepEqual(wrapCommentLines({ ...text, isDescribed: false }, 3, 400, measure), ['Validates incoming request.']);
});

test('cardText: wraps long lines and clips words wider than the card', () => {
    const text = { summary: 'Reads a_very_long_identifier_that_does_not_fit now', description: '', isDescribed: true };
    assert.deepEqual(wrapCommentLines(text, 4, 160, measure), ['Reads', 'a_very_long_identif…', 'now']);
    assert.deepEqual(wrapCommentLines(text, 2, 160, measure), ['Reads', 'a_very_long_identif…']);
});

test('cardText: uses fewer lines if they suffice', () => {
    assert.deepEqual(wrapCommentLines({ summary: 'Short summary', description: '', isDescribed: true }, 4, 400, measure), ['Short summary']);
    assert.deepEqual(wrapCommentLines({ summary: '', description: '', isDescribed: true }, 4, 400, measure), ['']);
});

test('cardText: clips to the width including the ellipsis', () => {
    assert.equal(clipToWidth('abc', 24, measure), 'abc');
    assert.equal(clipToWidth('ab cd', 32, measure), 'ab…');
    assert.equal(clipToWidth('abc', 8, measure), '…');
});
