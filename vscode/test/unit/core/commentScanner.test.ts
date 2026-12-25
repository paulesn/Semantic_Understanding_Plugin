import assert from 'node:assert/strict';
import { test } from 'node:test';
import { blockCommentAt, scanLines } from '../../../src/core/lang/commentScanner.ts';
import { C_STYLE, type CommentSyntax, HASH_STYLE, JAVA_STYLE, JS_STYLE, JVM_STYLE, RUST_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { assertFast, linesOf } from '../textSupport.ts';

/** Compares every line's comment, listed as `line:text`. */
function assertComments(syntax: CommentSyntax, source: string, ...expected: readonly string[]): void {
    const lines = linesOf(source);
    const actual = scanLines(lines, syntax).flatMap(({ commentColumn }, index) =>
        commentColumn === undefined ? [] : [`${index}:${lines[index]?.slice(commentColumn)}`],
    );
    assert.deepEqual(actual, expected);
}

test('commentScanner: Rust raw strings, byte strings, and plain strings span lines', () => {
    assertComments(
        C_STYLE,
        String.raw`
        let query = r#"
            select "a" // not a comment
            -- "# // after raw
        let plain = "first // no
            second // no"; // after plain
        let bytes = br##"x "# // no"##; // bytes
        let c = cr"C:\"; // c string
        `,
        ...['2:// after raw', '4:// after plain', '5:// bytes', '6:// c string'],
    );
});

test('commentScanner: lifetimes, labels, and char literals do not open strings', () => {
    assertComments(
        C_STYLE,
        String.raw`
        fn longest<'a>(x: &'a str, y: &'a str) -> &'a str { // lifetimes
        'outer: loop { // label
        let quote = '"'; // quote
        let escaped = ('\'', '\\', '\u{1F600}', b'\''); // escapes
        let emoji = '😀'; // surrogate pair
        let raw = r#type; // raw identifier
        `,
        ...['0:// lifetimes', '1:// label', '2:// quote', '3:// escapes', '4:// surrogate pair', '5:// raw identifier'],
    );
});

test('commentScanner: C++ digit separators, prefixed chars, and raw strings', () => {
    assertComments(
        C_STYLE,
        `
        int big = 1'000'000; // digits
        auto hex = 0xFF'FFu; // hex
        wchar_t w = L'"'; // wide
        auto raw = R"sql(
            select ")" // no
        )sql"; // raw
        auto url = u8R"(http://x)"; // utf8
        `,
        ...['0:// digits', '1:// hex', '2:// wide', '5:// raw', '6:// utf8'],
    );
    assertComments(C_STYLE, 'log(R"too long for a delimiter: "); // (note)', '0:// (note)');
});

test('commentScanner: block comments span lines', () => {
    assertComments(
        C_STYLE,
        `
        /* open // no
           still "open // no
         */ int x; // after
        int y; /* one */ /* two */ // both
        `,
        ...['2:// after', '3:// both'],
    );
});

test('commentScanner: only Rust and Kotlin nest block comments', () => {
    const source = `
        /* a /* b */ int x; // x
         */ int y; // y
        /*/ */ int z; // z
        /*/**/*/ int w; // w
    `;
    for (const syntax of [RUST_STYLE, JVM_STYLE]) {
        assertComments(syntax, source, '1:// y', '2:// z', '3:// w');
    }
    for (const syntax of [C_STYLE, JAVA_STYLE, JS_STYLE]) {
        assertComments(syntax, source, '0:// x', '1:// y', '2:// z', '3:// w');
    }
    assert.deepEqual(scanLines(['a /* b /* c */ d */ e'], RUST_STYLE)[0]?.kinds, 'cc/////////////////cc');
});

test('commentScanner: an unterminated nested comment does not swallow the rest of the file', () => {
    assertComments(RUST_STYLE, ['/* a /* b */', 'c(); // c', '/* d */ // d'].join('\n'), '1:// c', '2:// d');
    const deep = '/*'.repeat(100_000);
    assert.equal(scanLines([deep, 'c(); // c'], RUST_STYLE)[1]?.commentColumn, 5);
    assert.equal(blockCommentAt([deep, 'c();'], 0, RUST_STYLE).length, 2);
});

test('commentScanner: reads a block comment without the code around it', () => {
    const lines = ['  /* a', ' /* b */ c', '', ' */ d(); /* e */', 'f();'];
    assert.deepEqual(blockCommentAt(lines, 0, RUST_STYLE), ['/* a', ' /* b */ c', '', ' */']);
    assert.deepEqual(blockCommentAt(lines, 0, C_STYLE), ['/* a', ' /* b */']);
    assert.deepEqual(blockCommentAt(['/* a', '', 'b'], 0, C_STYLE), ['/* a', '', 'b']);
});

test('commentScanner: JavaScript strings, templates, and interpolation', () => {
    assertComments(
        JS_STYLE,
        `
        const url = 'http://x'; // single
        const it = "it's"; // apostrophe
        const t = \`a // no
          \${items.map((i) => { // inside interpolation
            return \`<li>\${i} // no</li>\`;
          })} // no
          // no\`; // after template
        const cont = 'a \\
          // no'; // after continuation
        `,
        ...['0:// single', '1:// apostrophe', '3:// inside interpolation', '6:// after template', '8:// after continuation'],
    );
});

test('commentScanner: JavaScript regular expressions and divisions', () => {
    assertComments(
        JS_STYLE,
        `
        const a = /\\/\\//.test(s); // escaped slashes
        const b = s.replace(/["'\`]/g, ""); // quotes
        const c = /[/"]/; // class
        const d = x => /"/.test(x); // arrow
        if (a) return /'/; // return
        const e = total / count; // division
        const f = (a + b) / 2 / c; // two divisions
          / total; // leading division
        `,
        ...['0:// escaped slashes', '1:// quotes', '2:// class', '3:// arrow', '4:// return'],
        ...['5:// division', '6:// two divisions', '7:// leading division'],
    );
});

test('commentScanner: JSX comments, URLs in text, and self-closing tags', () => {
    assertComments(
        JS_STYLE,
        `
        <p>Visit http://example.com now</p>
        <Foo a={b} /> {/* trailing */}
        {/* standalone */}
        {/* leading */} <Bar />
        {/* wrapped
            // no */}
        <br /> // code
        `,
        ...['1:{/* trailing */}', '2:{/* standalone */}', '6:// code'],
    );
    assertComments(JS_STYLE, '{/* code */ a /* follows */}');
});

test('commentScanner: long lines and deep nesting take no longer than their length requires', () => {
    assertFast(() => scanLines(['[/'.repeat(200_000)], JS_STYLE));
    assertFast(() => scanLines([`${'[/'.repeat(200_000)}]//`], JS_STYLE));
    assertFast(() => scanLines(['{/**/}'.repeat(100_000) + ' '.repeat(400_000)], JS_STYLE));
    assertFast(() => scanLines([...Array<string>(50_000).fill('`${'), ...Array<string>(50_000).fill('"')], JS_STYLE));
});

test('commentScanner: Python strings and docstrings', () => {
    assertComments(
        HASH_STYLE,
        `
        def f():  # signature
            '''Summary # no
            # no
            '''  # after docstring
            a = "#" + '#'  # quotes
            b = """say "hi" \\""" # no"""  # escaped
            c = r"\\"#"  # raw
            d = "it's"  # apostrophe
        `,
        ...['0:# signature', '3:# after docstring', '4:# quotes', '5:# escaped', '6:# raw', '7:# apostrophe'],
    );
});

test('commentScanner: Java text blocks and Kotlin raw strings', () => {
    assertComments(
        JVM_STYLE,
        `
        String s = """
            a \\""" b // no
            """; // text block
        val path = """ C:\\""" // raw string without escapes
        val quoted = """say "hi"""" // extra quote
        char c = '"'; // char
        `,
        ...['2:// text block', '3:// raw string without escapes', '4:// extra quote', '5:// char'],
    );
});

test('commentScanner: string templates may contain quotes but no comments', () => {
    assertComments(
        JVM_STYLE,
        `
        val a = "\${if (x) "http://a" else "b"}" // nested quotes
        @Value("\${service.url:http://localhost:8080}") // placeholder
        String open = "\${" + name; // unbalanced
        int next = 1; // recovered
        val wrapped = "url=\${
            if (x) "http://a" else "b"
        }, // no" // after wrapped template
        `,
        ...['0:// nested quotes', '1:// placeholder', '3:// recovered', '6:// after wrapped template'],
    );
});

test('commentScanner: an unterminated literal does not swallow the rest of the file', () => {
    assertComments(
        JS_STYLE,
        `
        const a = 1; // before
        const broken = \`oops // no
        const b = 2; // after
        `,
        ...['0:// before', '2:// after'],
    );
    assertComments(
        C_STYLE,
        `
        /* never closed // no
        let b = "also open; // no
        let c = 1; // after
        `,
        '2:// after',
    );
});

test('commentScanner: reports the context at line boundaries and blanks out literals', () => {
    const scanned = scanLines(["x = f('(', '''a", '  b(', "''')  # c", '/* no */'], HASH_STYLE);
    assert.deepEqual(scanned.map((line) => line.start), ['CODE', 'STRING', 'STRING', 'CODE']);
    assert.deepEqual(scanned.slice(0, 3).map((line) => line.code), ['x = f(   ,     ', '    ', '   )     ']);
    assert.equal(scanned[3]?.commentColumn, undefined);
});

test('commentScanner: tells what each column belongs to', () => {
    const kinds = (syntax: CommentSyntax, ...lines: readonly string[]) => scanLines(lines, syntax).map((line) => line.kinds);
    assert.deepEqual(kinds(C_STYLE, "a(' ', /* b */ 1) // c"), ['ccssscc///////cccc////']);
    assert.deepEqual(kinds(HASH_STYLE, "a = '''b", "c''' + d # e"), ['ccccssss', 'ssssccccc///']);
    assert.deepEqual(kinds(JS_STYLE, "`a ${b + 'c' /* d */} e`"), ['sssccccccsssc///////csss']);
});

test('commentScanner: only Kotlin has templates in ordinary strings', () => {
    const source = 'a.startsWith("${"); // note\nb.endsWith("}"); // note';
    assertComments(JAVA_STYLE, source, '0:// note', '1:// note');
    assertComments(JVM_STYLE, '"${a("//")}" // note', '0:// note');
});

test('commentScanner: apostrophes in JSX text start no string', () => {
    const source = "<p>Don't</p> // note\nimport'a // b'; // note\ncase'c // d': // note";
    assertComments(JS_STYLE, source, '0:// note', '1:// note', '2:// note');
});

test('commentScanner: asks for the syntax in effect only where a comment seems to start', () => {
    const asked: string[] = [];
    const scanned = scanLines(['a // b {/* c */}', 'd'], JS_STYLE, (line, column) => {
        asked.push(`${line}:${column}`);
        return JS_STYLE.alternates[0] ?? JS_STYLE;
    });
    assert.equal(scanned[0]?.commentColumn, 7);
    assert.deepEqual(asked, ['0:2', '0:7']);
});
