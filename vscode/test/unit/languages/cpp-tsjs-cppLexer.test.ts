import assert from 'node:assert/strict';
import { test } from 'node:test';
import { tokenize, tokenizeDirective } from '../../../src/languages/cpp/lexer.ts';
import { joinTokens } from '../../../src/languages/cpp/tokens.ts';

function tokens(text: string): string[] {
    return tokenize(text).tokens.map((token) => token.text);
}

test('cpp: reads raw strings up to their own delimiter', () => {
    const { tokens: found } = tokenize('auto s = u8R"x(a " )" // {\n)x"; next');
    assert.deepEqual(found.map((token) => token.text), ['auto', 's', '=', 'u8R"x(a " )" // {\n)x"', ';', 'next']);
    assert.deepEqual([found[3]?.line, found[3]?.endLine, found[5]?.line], [0, 1, 1]);
});

test('cpp: an unterminated raw string ends with its line', () => {
    assert.deepEqual(tokens('f(R"(open\n}'), ['f', '(', 'R"(open', '}']);
    assert.deepEqual(tokens('R"bad delimiter(";'), ['R"bad delimiter("', ';']);
});

test('cpp: keeps escapes, prefixes, and suffixes inside of literals', () => {
    assert.deepEqual(tokens('L"a\\"b",'), ['L"a\\"b"', ',']);
    assert.deepEqual(tokens('"12"_kb;'), ['"12"_kb', ';']);
    assert.deepEqual(tokens("'\\'' u'\"' '{'"), ["'\\''", "u'\"'", "'{'"]);
});

test('cpp: tells digit separators from character literals', () => {
    assert.deepEqual(tokens("1'000'000;"), ["1'000'000", ';']);
    assert.deepEqual(tokens("0xFF'FF+1.5e-3f-.5"), ["0xFF'FF", '+', '1.5e-3f', '-', '.5']);
    assert.deepEqual(tokens('0xE+1'), ['0xE', '+', '1']);
    assert.deepEqual(tokens('0x1p-3'), ['0x1p-3']);
});

test('cpp: a lone quote does not swallow the line', () => {
    assert.deepEqual(tokens("don't {"), ['don', "'", 't', '{']);
});

test('cpp: splits closing angle brackets but not other operators', () => {
    assert.deepEqual(tokens('a<b<c>>d'), ['a', '<', 'b', '<', 'c', '>', '>', 'd']);
    assert.deepEqual(tokens('a<=>b<<c->d::e...'), ['a', '<=>', 'b', '<<', 'c', '->', 'd', '::', 'e', '...']);
});

test('cpp: line comments continue after a backslash', () => {
    const stream = tokenize('a; // one \\\n two\nb; /* c\nd */ e;');
    assert.deepEqual(stream.tokens.map((token) => token.text), ['a', ';', 'b', ';', 'e', ';']);
    assert.deepEqual(stream.comments.map(({ text, line, endLine }) => [text, line, endLine]), [
        ['// one \\\n two', 0, 1],
        ['/* c\nd */', 2, 3],
    ]);
    assert.equal(tokenize('a \\\n\\\r\n\n\nb').tokens.at(-1)?.line, 4);
});

test('cpp: knows which comments have their lines to themselves', () => {
    const { comments } = tokenize('  // own\nint a; // trailing\n/* a */ int b;\n/* c\n */\n#endif // d');
    assert.deepEqual(comments.map((comment) => comment.ownsLines), [true, false, false, true, false]);
});

test('cpp: reads directives with continuation lines and comments', () => {
    const stream = tokenize(
        '#  if  defined(A) && \\\n   B /* why\n */ > 2 // see above\nx;\n' +
            '#include "dir//a.h"\n  #define M(x) \'{\' \\\n  #x\ny # z',
    );
    assert.deepEqual(
        stream.directives.map(({ name, argument, line, endLine, tokenIndex }) => [name, argument, line, endLine, tokenIndex]),
        [
            ['if', 'defined(A) && B > 2', 0, 2, 0],
            ['include', '"dir//a.h"', 4, 4, 2],
            ['define', "M(x) '{' #x", 5, 6, 2],
        ],
    );
    assert.deepEqual(stream.tokens.map((token) => token.text), ['x', ';', 'y', '#', 'z']);
    assert.equal(stream.tokens.at(-1)?.line, 7);
});

test('cpp: tokenizes the inside of a directive on request', () => {
    const text = 'a;\n#define AREA(w) \\\n  ((w) * HEIGHT) // HEIGHT';
    const [directive] = tokenize(text).directives;
    assert.ok(directive);
    const found = tokenizeDirective(text, directive);
    assert.deepEqual(found.filter((token) => token.text === 'HEIGHT').map((token) => token.line), [2]);
    assert.ok(found.every((token) => text.slice(token.start, token.end) === token.text));
});

test('cpp: joins wrapped source into one line', () => {
    const joined = (text: string): string => joinTokens(tokenize(text).tokens);
    assert.equal(joined('template <\n  typename A, // first\n  typename B\n>'), 'template <typename A, typename B>');
    assert.equal(joined('void Foo::\n  bar(\n  int a\n  , int b\n) { a < b; }'), 'void Foo::bar(int a, int b) { a < b; }');
    assert.equal(joined('a <\n  b'), 'a < b');
});
