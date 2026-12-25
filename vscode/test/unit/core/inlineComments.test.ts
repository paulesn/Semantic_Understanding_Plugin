import assert from 'node:assert/strict';
import { test } from 'node:test';
import { C_STYLE, type CommentSyntax, HASH_STYLE, JS_STYLE, JSX_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { SourceText } from '../../../src/core/source.ts';
import {
    canAppendComment,
    computeCommentEdit,
    extractInlineComments,
    type InlineComment,
    inlineCommentOfLine,
} from '../../../src/core/split/inlineComments.ts';
import { trimIndent } from '../textSupport.ts';

function extract(source: string, syntax: CommentSyntax = C_STYLE, includeStandalone = false): InlineComment[] {
    return extractInlineComments(new SourceText(trimIndent(source)), syntax, { includeStandalone });
}

/** All comments, listed as `line:text`. */
function describe(source: string, syntax: CommentSyntax): string[] {
    return extract(source, syntax, true).map(({ line, text }) => `${line}:${text}`);
}

/** The line after changing its comment, or `undefined` if there is nothing to change. */
function edit(line: string, newText: string, syntax: CommentSyntax = C_STYLE): string | undefined {
    const change = computeCommentEdit(line, inlineCommentOfLine(line, 0, syntax), newText, syntax);
    return change && line.slice(0, change.startColumn) + change.replacement + line.slice(change.endColumn);
}

test('inlineComments: hides the white space before trailing comments', () => {
    const lines = ['fn main() {', '    let x = 42;   // answer to everything', '    let y = x + 1; // increment', '}'];
    const comments = extract(lines.join('\n'));
    assert.deepEqual(comments, [
        { line: 1, hiddenStartColumn: 15, startColumn: 18, endColumn: 41, text: 'answer to everything', isStandalone: false },
        { line: 2, hiddenStartColumn: 18, startColumn: 19, endColumn: 31, text: 'increment', isStandalone: false },
    ]);
});

test('inlineComments: ignores slashes inside of strings, escapes, raw strings, and char literals', () => {
    const source = String.raw`
        let url = "https://example.com/a//b";
        let escaped = "quote \" // not a comment"; // real comment
        let raw = r#"http://foo // still raw"#; // after raw
        let slash = '/'; // slash char
        fn borrow<'a>(s: &'a str) -> &'a str { s } // lifetime test
    `;
    assert.deepEqual(describe(source, C_STYLE), ['1:real comment', '2:after raw', '3:slash char', '4:lifetime test']);
});

test('inlineComments: ignores slashes inside of block comments', () => {
    assert.deepEqual(describe('let a = /* // hidden */ 1; // visible\nlet b = /* unclosed // hidden', C_STYLE), ['0:visible']);
});

test('inlineComments: excludes doc comments and block markers', () => {
    const source = `
        //! module doc
        /// outer doc comment
        // @step(validation): validate input
        let x = 1; // kept trailing
        // @end
        // region helpers
        // endregion
    `;
    assert.deepEqual(describe(source, C_STYLE), ['3:kept trailing']);
    const mentions = `
        // @step: Load
        // @desc: Reads from disk
        //#region Helpers
        // Region of interest
        // #endregion
        // @end
    `;
    assert.deepEqual(describe(mentions, JS_STYLE), ['3:Region of interest']);
});

test('inlineComments: standalone comments are optional', () => {
    const source = '// standalone explanation\nlet x = 1; // trailing note';
    assert.deepEqual(extract(source).map(({ line, isStandalone }) => [line, isStandalone]), [[1, false]]);
    assert.deepEqual(extract(source, C_STYLE, true).map(({ line, isStandalone }) => [line, isStandalone]), [[0, true], [1, false]]);
});

test('inlineComments: hash comments', () => {
    assert.deepEqual(extract('x = "http://example.com#anchor"  # python comment\n# standalone hash', HASH_STYLE).map(({ text }) => text), [
        'python comment',
    ]);
});

test('inlineComments: updates, deletes, and appends comments', () => {
    assert.equal(edit('    let x = 1;  // old note', 'new\nnote'), '    let x = 1;  // new note');
    for (const lineBreak of ['\r', '\u0085', '\u2028', '\u2029']) {
        assert.equal(edit('a();', `one${lineBreak}two()`), 'a();  // one two()', 'some languages end a line there');
    }
    assert.equal(edit('    let x = 1;  // old note', '   '), '    let x = 1;');
    assert.equal(edit('    // old note', ''), '    ');
    assert.equal(edit('    let y = 2;   ', 'added note'), '    let y = 2;  // added note');
    assert.equal(edit('    ', 'added note'), '    // added note');
    assert.equal(edit('    let y = 2;   ', '  '), undefined);
});

test('inlineComments: multi-line literals are never mistaken for comments', () => {
    const python = `
        def load():
            '''Reads the # config.

            # not a comment
            '''
            return parse("#")  # real
    `;
    assert.deepEqual(describe(python, HASH_STYLE), ['5:real']);
    assert.deepEqual(describe('const page = `\n  // not a comment\n`; // real', JS_STYLE), ['2:real']);
});

test('inlineComments: tool directives stay in the code', () => {
    const python = `
        import os  # noqa: F401
        x = f()  # type: ignore[no-untyped-call]
        y = g()  # explained  # noqa
        z = h()  # plain
    `;
    assert.deepEqual(describe(python, HASH_STYLE), ['3:plain']);
    const script = `
        // eslint-disable-next-line no-console
        console.log(a);
        // @ts-expect-error legacy API
        b(); // NOLINT
        // prettier-ignore
        c(); // plain
    `;
    assert.deepEqual(describe(script, JS_STYLE), ['5:plain']);
});

test('inlineComments: Python shebang and encoding lines are no comments', () => {
    const source = '#!/usr/bin/env python3\n# -*- coding: utf-8 -*-\n# Module notes\n#!not a shebang down here';
    assert.deepEqual(describe(source, HASH_STYLE), ['2:Module notes', '3:!not a shebang down here']);
});

test('inlineComments: JSX comments keep their own delimiters', () => {
    const line = '  <Header /> {/* old */}';
    assert.equal(edit(line, 'new */ note', JS_STYLE), '  <Header /> {/* new * / note */}');
    assert.equal(edit(line, '', JS_STYLE), '  <Header />');
    // Spaces between tags would be rendered
    assert.equal(edit('  <b>x</b>  ', 'bold', JSX_STYLE), '  <b>x</b>{/* bold */}');
});

test('inlineComments: cannot be appended inside of literals or after continuations', () => {
    const source = new SourceText("a = '''\n  text\n'''\nb = 1 + \\\n    2");
    assert.deepEqual(source.lines.map((_, line) => canAppendComment(source, line, HASH_STYLE)), [false, false, true, false, true]);
    assert.equal(canAppendComment(source, 5, HASH_STYLE), false);
});

test('inlineComments: delimiters only start comments where their syntax is in effect', () => {
    const source = new SourceText(
        trimIndent(`
            function skip() {/* nothing */}
            const page = <p>
                Edit // not a comment {/* real */}
                See https://example.com // text
            </p>; // code
        `),
    );
    const start = source.text.indexOf('Edit');
    const end = source.text.indexOf('</p>');
    const syntaxAt = (offset: number): CommentSyntax => (offset >= start && offset < end ? JSX_STYLE : JS_STYLE);
    const comments = extractInlineComments(source, JS_STYLE, { syntaxAt });
    assert.deepEqual(comments.map(({ line, text }) => `${line}:${text}`), ['2:real', '4:code']);
    assert.equal(source.line(2).slice(comments[0]?.startColumn, comments[0]?.endColumn), '{/* real */}');
});

test('inlineComments: the syntax is only looked up for candidates of mixed languages', () => {
    let lookups = 0;
    const syntaxAt = (): CommentSyntax => {
        lookups++;
        return JS_STYLE;
    };
    const source = new SourceText('a(); // one\nb();\nc("// no");\n');
    assert.equal(extractInlineComments(source, C_STYLE, { syntaxAt }).length, 1);
    assert.equal(lookups, 0);
    assert.equal(extractInlineComments(source, JS_STYLE, { syntaxAt }).length, 1);
    assert.equal(lookups, 1);
});

test('inlineComments: appending never changes rendered text', () => {
    const source = new SourceText('<p>\n  Two words\n  or more\n\n  <b>x</b>\n</p>');
    const syntaxAt = (offset: number): CommentSyntax => (offset >= 3 ? JSX_STYLE : JS_STYLE);
    // A comment behind "words" would join it with "or"
    assert.deepEqual(
        source.lines.map((_, line) => canAppendComment(source, line, JS_STYLE, syntaxAt)),
        [true, false, true, true, true, true],
    );
});

test('inlineComments: columns do not depend on the line endings', () => {
    const comments = extractInlineComments(new SourceText('a(); // one\r\nb(); // two\r\n'), C_STYLE);
    assert.deepEqual(comments.map(({ line, startColumn, endColumn }) => [line, startColumn, endColumn]), [[0, 5, 11], [1, 5, 11]]);
});
