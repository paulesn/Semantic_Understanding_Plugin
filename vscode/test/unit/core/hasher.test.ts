import assert from 'node:assert/strict';
import { test } from 'node:test';
import { newBlock } from '../../../src/core/blocks/models.ts';
import { freshnessFromBlame } from '../../../src/core/freshness/blame.ts';
import { blockBodyHash, identityKeys, linesHash, shortHash, splitCommentAndBody } from '../../../src/core/freshness/hasher.ts';
import { C_STYLE, type CommentSyntax, HASH_STYLE, JS_STYLE, RUST_STYLE } from '../../../src/core/lang/commentSyntax.ts';

const block = (startLine: number, endLine: number, summary = 'Validates request', kind: 'FUNCTION' | 'STEP' = 'FUNCTION') =>
    newBlock({ startLine, endLine, summary, kind });

test('hasher: the body hash ignores white space, blank lines, and comment-only lines', () => {
    const original = ['    fn calc(x: i32) -> i32 {', '        let y = x + 1;', '        y * 2', '    }'];
    const reformatted = [
        ...['fn calc(x: i32) -> i32 {', '', '    // temporary note', '    let   y = x + 1;'],
        ...['    /* longer', '       note */', '    y * 2', '}'],
    ];
    assert.equal(linesHash(original, { start: 0, end: 3 }, C_STYLE), linesHash(reformatted, { start: 0, end: 7 }, C_STYLE));
});

test('hasher: the body hash changes when code changes', () => {
    const hash = (body: string) => linesHash(['fn calc(x: i32) -> i32 {', body, '}'], { start: 0, end: 2 }, C_STYLE);
    assert.notEqual(hash('    x + 1'), hash('    x + 2'));
});

test('hasher: splits leading comments and body lines', () => {
    const lines = ['/// Validates request', '/// Checks auth token.', 'pub fn validate() {', '    true', '}'];
    assert.deepEqual(splitCommentAndBody(block(0, 4), lines, C_STYLE), { comment: { start: 0, end: 1 }, body: { start: 2, end: 4 } });
    assert.deepEqual(splitCommentAndBody(block(2, 4), lines, C_STYLE), { body: { start: 2, end: 4 } });
});

test('hasher: every kind of leading block comment is the comment range', () => {
    for (const opening of ['/**', '/*!', '/*']) {
        const lines = [opening, ' * Fades out.', ' */', 'void fade() {', '    peak = 0;', '}'];
        const parts = splitCommentAndBody(block(0, 5), lines, C_STYLE);
        assert.deepEqual(parts, { comment: { start: 0, end: 2 }, body: { start: 3, end: 5 } }, opening);
        // Edited code below an old comment
        const timestamps = new Map([[1, 10], [2, 10], [3, 10], [4, 10], [5, 20], [6, 10]]);
        assert.equal(freshnessFromBlame(timestamps, parts), 'STALE', opening);
    }
    const oneLine = ['/* Fades out. */', 'void fade() {', '}'];
    assert.deepEqual(splitCommentAndBody(block(0, 2), oneLine, C_STYLE), { comment: { start: 0, end: 0 }, body: { start: 1, end: 2 } });
});

test('hasher: the comment range includes nested comments', () => {
    const lines = ['/** Runs /* the', ' * body */', ' */', 'fn run() {', '}'];
    assert.deepEqual(splitCommentAndBody(block(0, 4), lines, RUST_STYLE).comment, { start: 0, end: 2 });
    assert.deepEqual(splitCommentAndBody(block(0, 2), lines, RUST_STYLE).comment, { start: 0, end: 2 });
});

test('hasher: a description inside of the body does not count as code', () => {
    const docLines = { start: 1, end: 1 };
    const hash = (docstring: string) =>
        blockBodyHash({ ...block(0, 2), docLines }, ['def load():', `    """${docstring}"""`, '    return 1'], HASH_STYLE);
    assert.equal(hash('Loads.'), hash('Reads the file.'));
});

test('hasher: identity keys do not depend on line numbers and tell duplicates apart', () => {
    const first = block(2, 5, 'Validate input', 'STEP');
    const second = block(10, 15, 'Validate input', 'STEP');
    const keys = identityKeys('src/main.rs', [first, second]);
    assert.deepEqual(identityKeys('src/main.rs', [{ ...first, startLine: 40, endLine: 43 }, second]), keys);
    assert.match(keys[0] ?? '', /^src\/main\.rs::STEP::[0-9a-f]{12}#0$/);
    assert.equal(keys[1], keys[0]?.replace('#0', '#1'));
    assert.match(identityKeys('a.rs', [{ ...first, symbolName: 'validate' }])[0] ?? '', /^a\.rs::validate::/);
});

test('hasher: hashes the UTF-8 encoding like the JetBrains plugin', () => {
    assert.equal(shortHash(''), 'e3b0c44298fc');
    assert.equal(shortHash('Prüft 😀'), shortHash(Buffer.from('Prüft 😀', 'utf8').toString('utf8')));
    assert.equal(shortHash('a\ud83db'), shortHash('a?b'));
});

test('hasher: the body hash survives formatters and reworded comments', () => {
    const hash = (syntax: CommentSyntax, ...lines: readonly string[]) => linesHash(lines, { start: 0, end: lines.length - 1 }, syntax);
    const original = hash(JS_STYLE, 'return api.post("/users", user.name, { a: 1 }); // Creates the user');
    assert.equal(hash(JS_STYLE, 'return api.post(', '  "/users",', '  user.name,', '  {a: 1},', '); // Stores it'), original);
    assert.notEqual(hash(JS_STYLE, 'return api.post("/users", user.mail, { a: 1 });'), original);
});

test('hasher: code behind a comment on the first line counts', () => {
    const hash = (first: string) => blockBodyHash(block(0, 2), [first, '    return 1;', '}'], C_STYLE);
    assert.notEqual(hash('/** One. */ int one() {'), hash('/** One. */ long one() {'));
    assert.equal(hash('/** One. */ int one() {'), hash('/** The number one. */ int one() {'));
});
