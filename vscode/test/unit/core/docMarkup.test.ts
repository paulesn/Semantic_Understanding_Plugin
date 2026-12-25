import assert from 'node:assert/strict';
import { test } from 'node:test';
import { docToPlainLines, docToPlainText } from '../../../src/core/lang/docMarkup.ts';
import { assertFast } from '../textSupport.ts';

function assertPlain(expected: string, text: string): void {
    assert.equal(docToPlainText(text), expected);
}

test('docMarkup: links show their label or target', () => {
    assertPlain('See Foo.bar.', 'See {@link Foo#bar}.');
    assertPlain('See the bar.', 'See {@link Foo#bar the bar}.');
    assertPlain('See bar(int, int).', 'See {@link #bar(int, int)}.');
    assertPlain('See the sum.', 'See {@linkplain Foo#bar(int, int) the sum}.');
    assertPlain('See the docs.', 'See {@link https://example.com/#top|the docs}.');
    assertPlain('See https://example.com/#top.', 'See {@link https://example.com/#top}.');
    assertPlain('See Foo and [Foo.bar].', 'See {@link\nFoo} and [Foo.bar].');
    assertPlain('Returns the Size, or {}', '{@return the {@link Size}, or {@code {}}}');
});

test('docMarkup: code is taken literally', () => {
    assertPlain('Returns List<b>x</b> &lt; {a: 1}', 'Returns {@code List<b>x</b> &lt; {a: 1}}');
    assertPlain('Escapes @Override', 'Escapes {@literal @}Override');
    assertPlain('Renders `<p>` and `&amp;` for a & b', 'Renders `<p>` and `&amp;` for <code>a &amp; b</code>');
});

test('docMarkup: HTML tags are removed', () => {
    assertPlain('Never null, see below', '<b>Never</b> null, <a href="#x">see <i>below</i></a>');
    assertPlain('First. Second', '<p>First.<br/>Second</p>');
    assertPlain('First.  Second', 'First. <p> <br> Second');
    assertPlain('A List<A> of links to <b>bold ones', 'A List<A> of <a href="#x">links</a> to <b>bold <b><i>ones</i></b>');
    assertPlain('a < b && c > d', '<code>a &lt; b &amp;&amp; c &gt; d</code>');
    assertPlain('&lt;', '&amp;lt;');
    assert.deepEqual(docToPlainLines(['First.', '', '<p>', '<b>Second', 'paragraph.</b>']), ['First.', 'Second', 'paragraph.']);
});

test('docMarkup: words formatted by Doxygen commands stay', () => {
    assertPlain('Scales size (or nullptr) by gain', 'Scales \\p size (or @c nullptr) by \\e gain');
    assertPlain('mail me@c example', 'mail me@c example');
});

test('docMarkup: code and prose without markup stay untouched', () => {
    const texts = ['Maps List<String> to Map<K, V>', 'a < b and c > d', 'Renders an <i> icon', '{ a: 1 }', 'x & y', 'C:\\path'];
    for (const text of texts) {
        assertPlain(text, text);
    }
});

test('docMarkup: long comments take no longer than their length requires', () => {
    for (const unit of ['<li>', '`', '{@link ', '{@code {a}', '&nbsp; ']) {
        assertFast(() => docToPlainText(unit.repeat(200_000)));
    }
    assertFast(() => docToPlainText('<b>'.repeat(100_000) + '</b>'.repeat(100_000)));
    assertFast(() => docToPlainText(`{@link${' '.repeat(400_000)}&`));
    assertPlain('{a}'.repeat(100_000), `{@code ${'{a}'.repeat(100_000)}}`);
});
