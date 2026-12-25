import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
    collapseWhitespace,
    ellipsized,
    hasLetterOrDigit,
    indentationOf,
    isBlank,
    isIdentifierPart,
    removePrefix,
    removeSuffix,
    startOf,
    substringAfter,
    substringAfterLast,
    substringBefore,
    trim,
    trimEnd,
} from '../../../src/core/text.ts';

test('text: trims exactly the characters Kotlin considers white space', () => {
    // As printed by `(0..0xFFFF).filter { it.toChar().isWhitespace() }` on the JVM
    const expected = [
        ...[0x9, 0xa, 0xb, 0xc, 0xd, 0x1c, 0x1d, 0x1e, 0x1f, 0x20, 0xa0, 0x1680],
        ...Array.from({ length: 11 }, (_, index) => 0x2000 + index),
        ...[0x2028, 0x2029, 0x202f, 0x205f, 0x3000],
    ];
    const actual = Array.from({ length: 0x10000 }, (_, code) => code).filter((code) => trim(String.fromCharCode(code)) === '');
    assert.deepEqual(actual, expected);
    assert.equal(trim('\u00a0 a b\u3000'), 'a b');
    assert.equal(trim('\ufeffa'), '\ufeffa');
});

test('text: collapses ASCII white space only', () => {
    assert.equal(collapseWhitespace('a \t\n\v\f\r b\u00a0\u00a0c'), 'a b\u00a0\u00a0c');
});

test('text: finds letters and digits of any script', () => {
    assert.equal(hasLetterOrDigit('--- * ---'), false);
    assert.equal(hasLetterOrDigit('- 說明'), true);
    // Kotlin looks at UTF-16 code units, for which mathematical letters are surrogates
    assert.equal(hasLetterOrDigit('𝒳'), false);
    assert.deepEqual(['a', 'é', '7', '_', '$', '-', ' ', ''].map(isIdentifierPart), [true, true, true, true, true, false, false, false]);
});

test('text: offers the string helpers of the Kotlin standard library', () => {
    assert.equal(trimEnd('a, ', ', '), 'a');
    assert.equal(isBlank(' \t'), true);
    assert.equal(indentationOf('\t  x'), '\t  ');
    assert.equal(removePrefix('#[x]', '#['), 'x]');
    assert.equal(removeSuffix('x]', ']'), 'x');
    assert.equal(substringBefore('a(b(c', '('), 'a');
    assert.equal(substringBefore('a', '('), 'a');
    assert.equal(substringAfter('a:b:c', ':'), 'b:c');
    assert.equal(substringAfter('a', '(', ''), '');
    assert.equal(substringAfterLast('a::b::c', '::'), 'c');
});

test('text: clips long text without tearing characters apart', () => {
    assert.equal(ellipsized('abcd', 4), 'abcd');
    assert.equal(ellipsized('abcde', 4), 'abc…');
    assert.equal(ellipsized('ab cde', 4), 'ab…');
    assert.equal(ellipsized('ab😀cd', 4), 'ab…');
    assert.equal(ellipsized('ab😀cd', 5), 'ab😀…');
    assert.equal(startOf('ab😀cd', 3), 'ab');
    assert.equal(startOf('ab😀cd', 4), 'ab😀');
    assert.equal(startOf('ab', 3), 'ab');
});
