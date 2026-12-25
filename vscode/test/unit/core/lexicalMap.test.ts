import assert from 'node:assert/strict';
import { test } from 'node:test';
import { LexicalMap } from '../../../src/core/fade/lexicalMap.ts';
import { isReservedWord } from '../../../src/core/fade/reservedWords.ts';
import { C_STYLE, type CommentSyntax, HASH_STYLE, JS_STYLE, JVM_STYLE, RUST_STYLE } from '../../../src/core/lang/commentSyntax.ts';

const ROLES: Readonly<Record<string, string>> = { c: 'CODE', k: 'COMMENT', s: 'STRING' };

/** Checks positions marked with single letters: `[c]` must be code, `[k]` comment, and `[s]` string. */
function assertRoles(syntax: CommentSyntax, sample: string): void {
    const map = new LexicalMap(sample, syntax);
    const probes = [...sample.matchAll(/\[([cks])]/g)];
    assert.ok(probes.length > 0);
    assert.deepEqual(probes.map((probe) => map.roleAt(probe.index + 1)), probes.map(([, role = '']) => ROLES[role]), sample);
}

test('lexicalMap: line and block comments', () => {
    assertRoles(C_STYLE, '[c] // [k] " [k]\n[c] /* [k] \n [k] */ [c]');
    assertRoles(JS_STYLE, '<p>[c]</p> {/* [k] */} [c]');
});

test('lexicalMap: only Rust and Kotlin nest block comments', () => {
    assertRoles(RUST_STYLE, '[c] /* [k] /* [k] */ [k] */ [c]');
    assertRoles(JVM_STYLE, '[c] /* [k] /* [k] */ [k] */ [c]');
    assertRoles(C_STYLE, '[c] /* [k] /* [k] */ [c]');
    assertRoles(RUST_STYLE, '[c] /* [k] /* [k] */ [k]');
});

test('lexicalMap: comment markers inside strings do not start comments', () => {
    assertRoles(C_STYLE, '[c] "http://[s] \\" [s]" [c] // [k]');
});

test('lexicalMap: character literals, lifetimes, and digit separators', () => {
    assertRoles(C_STYLE, `let q = '"'; [c] fn f<'a>(x: &'a str) [c] '\\'' [c] 1'000'000 [c]`);
});

test('lexicalMap: Rust strings span lines and raw strings ignore quotes', () => {
    assertRoles(C_STYLE, '"one [s]\n// two [s]" [c] r#"a " [s] "# [c] br"x\\" [c]');
});

test('lexicalMap: C++ raw strings end at their own delimiter', () => {
    assertRoles(C_STYLE, 'auto a = R"sql([s] )" [s] )sql"; [c] u8R"([s])" [c] FOR("[s]") [c]');
});

test('lexicalMap: an unterminated string ends with its line outside of Rust and C++', () => {
    assertRoles(JVM_STYLE, '"open [s]\n[c]');
});

test('lexicalMap: text blocks contain quotes and comment markers', () => {
    assertRoles(JVM_STYLE, '"""[s] " // [s]\n[s]""" [c]');
});

test('lexicalMap: Python hash comments and both quote styles', () => {
    assertRoles(HASH_STYLE, "'# [s]' [c] # [k] '\n'''[s]\n# [s]''' [c] / [c] // [c]");
});

test('lexicalMap: interpolated expressions are code', () => {
    assertRoles(JS_STYLE, "`[s] ${[c] + '}[s]' + { a: [c] }} [s]\n[s]` [c]");
    assertRoles(JVM_STYLE, '"${[s]" [c]\n} [c]');
});

test('reservedWords: tells keywords from identifiers per language', () => {
    assert.equal(isReservedWord('rust', 'fn'), true);
    assert.equal(isReservedWord('rust', 'self'), false);
    assert.equal(isReservedWord('kotlin', 'fun'), true);
    assert.equal(isReservedWord('java', 'fun'), false);
    assert.equal(isReservedWord('python', 'None'), true);
    assert.equal(isReservedWord('cpp', 'co_await'), true);
    assert.equal(isReservedWord('tsjs', 'from'), false);
    assert.equal(isReservedWord('unknown', 'if'), false);
});
