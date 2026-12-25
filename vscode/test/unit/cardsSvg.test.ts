import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { newBlock, type SemanticBlock } from '../../src/core/blocks/models.ts';
import { badgeIconPath } from '../../src/core/lang/annotationBadges.ts';
import { DEFAULT_PALETTES } from '../../src/core/ui/palette.ts';
import { advanceOf, lineHeightOf, measureText } from '../../src/editor/cards/cardFont.ts';
import { cardWidth, type CardFrame, type CardStyle, escapeXml, renderCard, renderFiller, rightEdgeOfCards, wantedRows } from '../../src/editor/cards/cardSvg.ts';

const STYLE: CardStyle = {
    font: { family: '"JetBrains Mono", monospace', size: 14, weight: 'normal', lineHeight: 19, letterSpacing: 0 },
    isHighContrast: false,
    accentColors: {},
    annotations: 'icons',
    maxSummaryLines: 1,
    isWrapping: false,
    badgeIcon: (category) => readFileSync(join(import.meta.dirname, '..', '..', badgeIconPath(category)), 'utf8'),
};
const FRAME: CardFrame = { width: 700, rows: 2, isBusy: false, isDimmed: false };

const SAVE = newBlock({
    startLine: 10,
    endLine: 29,
    kind: 'FUNCTION',
    summary: 'Stores the order.',
    description: 'Fails if there are no items.\nDoes not wait for the payment.',
    header: 'public boolean saveOrder(Order order)',
    symbolName: 'saveOrder',
    badges: ['@Transactional'],
    rawAnnotations: ['@Transactional'],
    freshness: 'FRESH',
});
const CONDITION = newBlock({ startLine: 3, endLine: 6, kind: 'CONTROL_FLOW', summary: 'if (a < b && "c" != d)', hasExplicitDescription: false });

/** Fails unless tags are balanced and special characters escaped. */
function assertWellFormed(svg: string): void {
    const open: string[] = [];
    const rest = svg.replace(/<(\/?)([a-zA-Z]+)((?:\s+[\w:-]+="[^"<&]*(?:&[#\w]+;[^"<&]*)*")*)\s*(\/?)>/g, (_, closing: string, name: string, __, empty: string) => {
        if (closing !== '') {
            assert.equal(open.pop(), name, svg);
        } else if (empty === '') {
            open.push(name);
        }
        return '';
    });
    assert.deepEqual(open, []);
    assert.doesNotMatch(rest, /<|&(?!(?:amp|lt|gt|quot|#39);)/, `not escaped: ${rest}`);
}

function textsOf(svg: string): string[] {
    return [...svg.matchAll(/<text[^>]*>([^<]*)<\/text>/g)].map(([, text = '']) => text);
}

/** Checks that nothing extends beyond the card and that texts on the same row do not overlap. */
function assertInside(rows: readonly string[], width: number): void {
    for (const row of rows) {
        const texts = [...row.matchAll(/<text x="([\d.]+)"[^>]*? textLength="([\d.]+)"/g)].map(([, x, length]) => [Number(x), Number(x) + Number(length)] as const);
        for (const [start, end] of texts) {
            assert.ok(start >= 10 && end <= width - 11, `${start}-${end} is not inside of ${width}: ${row}`);
        }
        const sorted = texts.toSorted(([a], [b]) => a - b);
        sorted.slice(1).forEach(([start], index) => assert.ok(start >= (sorted[index]?.[1] ?? 0) - 0.1, `overlapping text: ${row}`));
    }
}

test('cards: a declaration and its description are on separate rows', () => {
    const rows = renderCard(SAVE, FRAME, STYLE, 'dark');
    assert.equal(rows.length, 2);
    rows.forEach(assertWellFormed);
    assertInside(rows, 700);
    const [first = '', second = ''] = rows;
    assert.match(first, /^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg" width="700" height="19" viewBox="0 0 700 19"/);
    assert.match(second, /viewBox="0 19 700 19"/);
    assert.deepEqual(new Set(textsOf(first)), new Set(['FN', 'public boolean', 'saveOrder', '(Order order)', '20 lines']));
    assert.deepEqual(textsOf(second), ['Stores the order.']);
    const { accent, background, text } = DEFAULT_PALETTES.functionAndStep.dark;
    assert.match(first, new RegExp(`<text [^>]*fill="${accent}" font-weight="bold">saveOrder<`));
    assert.ok(first.includes(`fill="${background}"`) && second.includes(`fill="${background}"`));
    assert.match(second, new RegExp(`fill="${text}">Stores`));
    assert.ok(first.includes('<svg x='), 'the annotation has an icon');
    assert.ok(first.includes('#4CC366'), 'a green dot');
    assert.ok(renderCard({ ...SAVE, freshness: 'STALE' }, FRAME, STYLE, 'dark')[0]?.includes('#F5A623'), 'an amber dot');
    assert.ok(!renderCard({ ...SAVE, freshness: 'UNKNOWN' }, FRAME, STYLE, 'dark')[0]?.includes('<circle'), 'no dot');
});

test('cards: everything is aligned with the left edge, with or without a dot', () => {
    const leftEdges = (block: SemanticBlock): (string | undefined)[] =>
        renderCard(block, FRAME, STYLE, 'dark').map((row) => /<circle cx="(\d+)"|<rect x="(\d+)"|<text x="(\d+)"/.exec(row)?.slice(1).find((x) => x !== undefined));
    assert.deepEqual(leftEdges(SAVE), ['16', '14']);
    assert.deepEqual(leftEdges({ ...SAVE, freshness: 'UNKNOWN' }), ['12', '14']);
});

test('cards: blocks without a declaration have a single row', () => {
    const rows = renderCard(CONDITION, { ...FRAME, rows: 1 }, STYLE, 'light');
    rows.forEach(assertWellFormed);
    assert.deepEqual(textsOf(rows[0] ?? ''), ['FLOW', '4 lines', 'if (a &lt; b &amp;&amp; &quot;c&quot; != d)']);
    assert.match(rows[0] ?? '', /font-weight="bold">if \(a/);
    assert.equal(wantedRows(CONDITION, 700, STYLE), 1);
    assert.equal(wantedRows(SAVE, 700, STYLE), 2);
});

test('cards: a single row for a declaration holds the description as well', () => {
    const [described = ''] = renderCard(SAVE, { ...FRAME, rows: 1 }, STYLE, 'dark');
    assert.deepEqual(new Set(textsOf(described)), new Set(['FN', 'public boolean', 'saveOrder', '(Order order)', 'Stores the order.', '20 lines']));
    assertInside([described], 700);
    const undocumented = { ...SAVE, hasExplicitDescription: false, summary: 'saveOrder(...)' };
    const [card = ''] = renderCard(undocumented, { ...FRAME, rows: 1 }, STYLE, 'dark');
    assert.match(card, /font-style="italic">No description</);
    const [narrow = ''] = renderCard(undocumented, { ...FRAME, rows: 1, width: 400 }, STYLE, 'dark');
    assert.doesNotMatch(narrow, /No description/);
    assertInside([narrow], 400);
});

test('cards: descriptions are wrapped up to the maximum number of lines', () => {
    const style = { ...STYLE, maxSummaryLines: 3 };
    assert.equal(wantedRows(SAVE, 700, style), 4);
    const rows = renderCard(SAVE, { ...FRAME, rows: 4 }, style, 'dark');
    assert.deepEqual(rows.slice(1).flatMap(textsOf), ['Stores the order.', 'Fails if there are no items.', 'Does not wait for the payment.']);
    assert.deepEqual(renderCard(SAVE, { ...FRAME, rows: 3 }, style, 'dark').slice(1).flatMap(textsOf), ['Stores the order.', 'Fails if there are no items. …']);

    const step = newBlock({ startLine: 0, endLine: 20, kind: 'STEP', summary: 'word '.repeat(60).trim(), description: '' });
    assert.equal(wantedRows(step, 700, style), 3);
    const lines = renderCard(step, { ...FRAME, rows: 3 }, style, 'dark');
    assertInside(lines, 700);
    assert.match(lines[2] ?? '', /word w…<\/text>/);
    // The label of an undocumented block is not worth several lines
    assert.equal(wantedRows({ ...step, hasExplicitDescription: false }, 700, style), 1);
});

test('cards: descriptions from other files name their source', () => {
    const block = { ...SAVE, hasExplicitDescription: false, externalDescriptionSource: 'orders.hpp' };
    const [, row = ''] = renderCard(block, FRAME, STYLE, 'dark');
    assert.match(row, /font-style="italic">Stores the order\.</);
    assert.deepEqual(textsOf(row), ['Stores the order.', 'from orders.hpp']);
    const [, long = ''] = renderCard({ ...block, summary: 'A very long text. '.repeat(20) }, FRAME, STYLE, 'dark');
    assert.match(long, /…<.*from orders\.hpp/);
    assertInside([long], 700);
    const [, narrow = ''] = renderCard({ ...block, externalDescriptionSource: 'a/very/long/path/to/some/orders.hpp' }, { ...FRAME, width: 400 }, STYLE, 'dark');
    assert.deepEqual(textsOf(narrow), ['Stores the order.']);
});

test('cards: annotations are shown as icons, texts, or not at all', () => {
    const badges = ['#[test]', '#[tokio::test]', '#[inline]', '#[allow(x)]', '#[must_use]', '#[cfg(test)]', '#[derive(A)]', '#[deprecated]'];
    const block = { ...SAVE, badges, rawAnnotations: badges };
    const [icons = ''] = renderCard(block, FRAME, STYLE, 'dark');
    assert.equal(icons.match(/<svg x=/g)?.length, 5, 'tests share an icon');
    assert.ok(textsOf(icons).includes('+2'));
    assertWellFormed(icons);
    const [texts = ''] = renderCard(block, FRAME, { ...STYLE, annotations: 'text' }, 'dark');
    assert.deepEqual(textsOf(texts).filter((text) => /[#+]/.test(text)), ['#[test]', '#[tokio::test]', '#[inline]', '+5']);
    assertInside([texts], 700);
    const [hidden = ''] = renderCard(block, FRAME, { ...STYLE, annotations: 'hidden' }, 'dark');
    assert.doesNotMatch(hidden, /<svg x=|#\[test\]/);
    const [narrow = ''] = renderCard(block, { ...FRAME, width: 340 }, { ...STYLE, annotations: 'text' }, 'dark');
    assert.doesNotMatch(narrow, /#\[test\]/, 'the declaration is more important');
    assertInside([narrow], 340);
});

test('cards: states', () => {
    const [busy = ''] = renderCard(SAVE, { ...FRAME, isBusy: true }, STYLE, 'dark');
    assertWellFormed(busy.replace(/<style>.*<\/style>/, ''));
    assert.ok(textsOf(busy).includes('AI') && busy.includes('prefers-reduced-motion'));
    const dimmed = renderCard(SAVE, { ...FRAME, isDimmed: true }, STYLE, 'dark');
    assert.ok(dimmed.every((row) => row.includes('opacity="0.4">')));
    assert.ok(!renderCard(SAVE, FRAME, STYLE, 'dark').some((row) => row.includes('opacity="0.4">')));
    const [contrast = ''] = renderCard(SAVE, FRAME, { ...STYLE, isHighContrast: true }, 'dark');
    assert.match(contrast, /fill="#000000" stroke="#66A3FF"/);
    const [light = ''] = renderCard(SAVE, FRAME, { ...STYLE, isHighContrast: true }, 'light');
    assert.match(light, /fill="#FFFFFF" stroke="#2A6CD4"/);
    const [custom = ''] = renderCard(SAVE, FRAME, { ...STYLE, accentColors: { functionAndStep: '#C2388F' } }, 'light');
    assert.ok(!custom.includes(DEFAULT_PALETTES.functionAndStep.light.accent));
    assertWellFormed(renderFiller(SAVE, 700, STYLE, 'dark'));
});

test('cards: any text gives a valid image that fits', () => {
    const names = ['operator<', '</text>', 'a"b\'c', '\u0000\u0007\ud800x', '数据处理函数', '👩‍👩‍👧 family', '\u200b\u0301', 'x'.repeat(5000), '', '  '];
    const kinds = ['FUNCTION', 'TYPE', 'PREPROCESSOR', 'REGION'] as const;
    for (const [index, name] of names.entries()) {
        for (const width of [320, 500, 900]) {
            for (const annotations of ['icons', 'text'] as const) {
                const block: SemanticBlock = {
                    ...SAVE,
                    kind: kinds[index % kinds.length] ?? 'STEP',
                    header: `fn ${name}(${name}: ${name}) -> ${name}`,
                    symbolName: name,
                    summary: `${name} ${name}`,
                    description: `${name}\n\n${name}`,
                    badges: [name, `@${name}`],
                    rawAnnotations: [name, `@${name}`],
                };
                for (const rows of [1, 2, 4]) {
                    const style = { ...STYLE, annotations, maxSummaryLines: rows };
                    const images = renderCard(block, { width, rows, isBusy: index % 2 === 0, isDimmed: false }, style, 'dark');
                    assert.equal(images.length, rows);
                    images.forEach((image) => assertWellFormed(image.replace(/<style>.*<\/style>/, '')));
                    assertInside(images, width);
                    assert.ok(images.every((image) => !/\p{Surrogate}/u.test(image) && image.length < 12_000));
                    assert.ok(wantedRows(block, width, style) >= 1);
                }
            }
        }
    }
});

test('cards: XML is escaped', () => {
    assert.equal(escapeXml(`<a href="x">'&'</a>`), '&lt;a href=&quot;x&quot;&gt;&#39;&amp;&#39;&lt;/a&gt;');
    assert.equal(escapeXml('a\u0000b\u001fc\ud800d\ufffe\te\n😀'), 'abcd\te\n😀');
});

test('cards: all cards of a file end at the same column', () => {
    const character = 14 * advanceOf(STYLE.font.family);
    const indentationOf = ({ startLine }: SemanticBlock): number => startLine;
    const edge = rightEdgeOfCards([SAVE, CONDITION], indentationOf, STYLE);
    assert.ok(edge > 48 * character && edge < 100 * character);
    assert.equal(cardWidth(edge, 0, STYLE).width, edge);
    assert.deepEqual(cardWidth(edge, 4, STYLE), { width: edge - 4 * character, isAligned: true });
    assert.equal(cardWidth(edge, 60, STYLE).isAligned, false);
    assert.equal(rightEdgeOfCards([], indentationOf, STYLE), 48 * character);
    assert.equal(rightEdgeOfCards([{ ...SAVE, summary: 'x'.repeat(300) }], indentationOf, STYLE), 100 * character);
    // At its natural width, nothing is shortened
    const natural = rightEdgeOfCards([SAVE], () => 0, STYLE);
    assert.ok(renderCard(SAVE, { ...FRAME, width: natural }, STYLE, 'dark').every((row) => !row.includes('…')));
});

test('cards: font metrics', () => {
    assert.equal(advanceOf("Consolas, 'Courier New', monospace"), 0.55);
    assert.equal(advanceOf('"Cascadia Code NF"'), 0.586);
    assert.equal(advanceOf("'Droid Sans Mono', 'monospace', monospace"), 0.602);
    assert.equal(measureText('abc', 10, 0.6), 18);
    assert.equal(measureText('a数b', 10, 0.6), 22);
    assert.equal(measureText('e\u0301', 10, 0.6), 6);
    assert.equal(lineHeightOf(0, 14, false), 19);
    assert.equal(lineHeightOf(0, 12, true), 18);
    assert.equal(lineHeightOf(1.5, 14, false), 21);
    assert.equal(lineHeightOf(24, 14, false), 24);
    assert.equal(lineHeightOf(0.1, 14, false), 8);
});

test('cards: rendering is fast', () => {
    const start = performance.now();
    for (let index = 0; index < 500; index++) {
        renderCard({ ...SAVE, summary: `Card ${index} ${'and more '.repeat(20)}` }, FRAME, STYLE, 'dark');
    }
    assert.ok(performance.now() - start < 1500);
});
