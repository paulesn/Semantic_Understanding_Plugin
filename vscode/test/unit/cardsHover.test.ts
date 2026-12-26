import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { newBlock } from '../../src/core/blocks/models.ts';
import { cardHoverMarkdown, type CardHoverOptions, escapeMarkdown, HOVER_COMMANDS } from '../../src/editor/cards/cardHover.ts';

const OPTIONS: CardHoverOptions = { uri: 'file:///home/me/a b.rs', languageId: 'rust', isModelConfigured: true, isBusy: false };
const BLOCK = newBlock({
    startLine: 9,
    endLine: 19,
    kind: 'FUNCTION',
    summary: 'Loads *all* <orders>.',
    description: 'First line.\nSecond line with $(icon) and [link](command:x).',
    header: 'fn load() -> Vec<Order>',
    symbolName: 'load',
    badges: ['#[test]'],
    rawAnnotations: ['#[tokio::test(flavor = "multi_thread")]'],
    freshness: 'STALE',
    details: ['Catches: A | B'],
});

test('cards: the hover describes the block', () => {
    const sections = cardHoverMarkdown(BLOCK, OPTIONS).split('\n\n');
    assert.equal(sections[0], '**\\[FN\\] Loads \\*all\\* \\<orders\\>\\.**');
    assert.equal(sections[1], '```rust\nfn load() -> Vec<Order>\n```');
    assert.equal(
        sections[2],
        [
            'Lines 10–20 (11 lines)',
            '`#[tokio::test(flavor = "multi_thread")]`',
            '$(warning) **Potentially outdated**: the code changed since the description was written',
            'Catches\\: A \\| B',
        ].join('  \n'),
    );
    assert.equal(sections[3], 'First line\\.  \nSecond line with \\$\\(icon\\) and \\[link\\]\\(command\\:x\\)\\.');
    assert.equal(sections[4], '---');
    assert.match(cardHoverMarkdown({ ...BLOCK, freshness: 'FRESH' }, OPTIONS), /\$\(pass\) Description up to date/);
    assert.doesNotMatch(cardHoverMarkdown({ ...BLOCK, freshness: 'UNKNOWN' }, OPTIONS), /up to date|outdated/);
    assert.match(cardHoverMarkdown({ ...BLOCK, externalDescriptionSource: 'a_b.hpp' }, OPTIONS), /Description from a\\_b\\\.hpp/);
});

function linksOf(markdown: string): Record<string, string> {
    return Object.fromEntries([...markdown.matchAll(/\[\$\([\w-]+\) ([^\]]+)\]\(command:([^ ]+) "[^"]+"\)/g)].map(([, label = '', target = '']) => [label, target]));
}

test('cards: the hover offers what is possible', () => {
    const links = linksOf(cardHoverMarkdown(BLOCK, OPTIONS));
    assert.deepEqual(Object.keys(links), ['Expand', 'Edit description', 'Show changes', 'Mark as accurate', 'Move up', 'Move down']);
    const [command, query = ''] = links['Expand']?.split('?') ?? [];
    assert.equal(command, 'semanticUnderstanding.toggleBlock');
    assert.deepEqual(JSON.parse(decodeURIComponent(query)), [{ uri: OPTIONS.uri, startLine: 9, endLine: 19 }]);

    const upToDate = linksOf(cardHoverMarkdown({ ...BLOCK, freshness: 'FRESH' }, OPTIONS));
    assert.deepEqual(Object.keys(upToDate), ['Expand', 'Edit description', 'Move up', 'Move down']);
    const undocumented = { ...BLOCK, hasExplicitDescription: false };
    assert.deepEqual(Object.keys(linksOf(cardHoverMarkdown(undocumented, OPTIONS))), ['Expand', 'Add description', 'Generate with AI', 'Move up', 'Move down']);
    const unconfigured = linksOf(cardHoverMarkdown(undocumented, { ...OPTIONS, isModelConfigured: false }));
    assert.equal(unconfigured['Add model here'], 'semanticUnderstanding.setupProvider');
    const busy = cardHoverMarkdown(undocumented, { ...OPTIONS, isBusy: true });
    assert.ok(busy.includes('Generating description') && !('Generate with AI' in linksOf(busy)));
});

test('cards: the hover only runs commands of this extension', () => {
    const { contributes } = JSON.parse(readFileSync(join(import.meta.dirname, '..', '..', 'package.json'), 'utf8')) as {
        contributes: { commands: { command: string }[] };
    };
    const declared = contributes.commands.map(({ command }) => command);
    assert.deepEqual(HOVER_COMMANDS.filter((command) => !declared.includes(command)), []);
    const blocks = [BLOCK, { ...BLOCK, hasExplicitDescription: false }];
    const used = blocks.flatMap((block) => [true, false].flatMap((isModelConfigured) => Object.values(linksOf(cardHoverMarkdown(block, { ...OPTIONS, isModelConfigured })))));
    assert.deepEqual(used.map((target) => target.split('?')[0] ?? '').filter((command) => !HOVER_COMMANDS.includes(command)), []);
});

test('cards: text from the document cannot add anything to the hover', () => {
    assert.equal(escapeMarkdown('a\r\n# b'), 'a \\# b');
    assert.equal(escapeMarkdown('https://x.y <img src=x>'), 'https\\:\\/\\/x\\.y \\<img src\\=x\\>');
    const hostile = '```\n[x](command:evil) $(x) <a href="command:evil">';
    const block = { ...BLOCK, summary: hostile, description: hostile, header: hostile, rawAnnotations: [hostile], details: [hostile] };
    const markdown = cardHoverMarkdown(block, OPTIONS);
    // Outside of code, every bracket is escaped
    const prose = markdown.replace(/^(`{3,}).*\n[^]*?\n\1$/gm, '').replace(/(?<!`)(`+)(?!`)[^]*?(?<!`)\1(?!`)/g, '');
    assert.doesNotMatch(prose, /(?<!\\)\]\(command:evil|(?<!\\)<|(?<!\\)\$\(x/);
    assert.ok(markdown.includes('\n````'), 'a longer fence than any in the code');
});
