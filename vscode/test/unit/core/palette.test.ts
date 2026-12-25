import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { KIND_LABELS, type SemanticBlockKind } from '../../../src/core/blocks/models.ts';
import {
    type CardPalette,
    contrastRatio,
    DEFAULT_PALETTES,
    derivePalette,
    PALETTE_GROUPS,
    paletteFor,
    paletteGroupOf,
    parseHexColor,
    type ThemeKind,
    toHexColor,
} from '../../../src/core/ui/palette.ts';

const THEMES: readonly ThemeKind[] = ['light', 'dark'];
const KINDS = Object.keys(KIND_LABELS) as SemanticBlockKind[];
const ACCENTS = [
    ...[0xffffff, 0x000000, 0x808080, 0xffff00, 0x00ffff, 0xff00ff, 0xff0000, 0x00ff00, 0x0000ff],
    ...[0x2a6cd4, 0xc87a12, 0xe91e63, 0x1b1b1b, 0xf5f5dc, 0x7f6a00, 0x4b0082],
];

function contrast(first: string, second: string): number {
    return contrastRatio(parseHexColor(first) ?? NaN, parseHexColor(second) ?? NaN);
}

function assertReadable(name: string, palette: CardPalette, borderContrast: number, badgeContrast: number): void {
    const minimums = [
        [4.5, palette.text, palette.background],
        [4.5, palette.text, palette.badgeBackground],
        [borderContrast, palette.border, palette.background],
        [badgeContrast, palette.badgeBackground, palette.background],
    ] as const;
    for (const [minimum, first, second] of minimums) {
        assert.ok(contrast(first, second) >= minimum, `${name}: ${first} on ${second}`);
    }
}

test('palette: every block kind belongs to exactly one group', () => {
    for (const kind of KINDS) {
        const groups = Object.entries(PALETTE_GROUPS).filter(([, kinds]) => (kinds as readonly SemanticBlockKind[]).includes(kind));
        assert.deepEqual(groups.map(([group]) => group), [paletteGroupOf(kind)], kind);
    }
});

test('palette: the groups are those of the accent color setting', () => {
    const manifest = readFileSync(join(import.meta.dirname, '..', '..', '..', 'package.json'), 'utf8');
    for (const group of Object.keys(PALETTE_GROUPS)) {
        assert.ok(manifest.includes(`"${group}": {`), group);
    }
});

test('palette: built-in palettes are readable', () => {
    for (const [group, palettes] of Object.entries(DEFAULT_PALETTES)) {
        for (const theme of THEMES) {
            assertReadable(`${group} ${theme}`, palettes[theme], 1.3, 1.05);
        }
    }
});

test('palette: derived palettes are readable for any accent and follow the theme', () => {
    for (const accent of ACCENTS) {
        for (const theme of THEMES) {
            const palette = derivePalette(accent, theme);
            assertReadable(`${toHexColor(accent)} ${theme}`, palette, 1.3, 1.1);
            assert.ok(contrast(palette.accent, palette.badgeBackground) >= 4.5, `${toHexColor(accent)} ${theme}`);
        }
        assert.ok(contrast(derivePalette(accent, 'light').background, '#000000') > 10);
        assert.ok(contrast(derivePalette(accent, 'dark').background, '#FFFFFF') > 8);
    }
});

test('palette: derives the same colors as the JetBrains plugin', () => {
    const colors = ({ background, border, accent, badgeBackground, text }: CardPalette) => [background, border, accent, badgeBackground, text];
    assert.deepEqual(colors(derivePalette(0x2a6cd4, 'light')), ['#EAF0FB', '#AAC4EE', '#2661BF', '#D4E2F6', '#0B1B35']);
    assert.deepEqual(colors(derivePalette(0x2a6cd4, 'dark')), ['#202D42', '#24467B', '#759FE3', '#223657', '#DFE9F9']);
    assert.deepEqual(colors(derivePalette(0xffff00, 'light')), ['#FFFFE6', '#D9D982', '#666600', '#F2F2C2', '#404000']);
    assert.deepEqual(colors(derivePalette(0xffff00, 'dark')), ['#47471C', '#8F8F11', '#FFFF00', '#626218', '#FFFFFF']);
});

test('palette: computes the WCAG contrast', () => {
    assert.ok(Math.abs(contrastRatio(0x000000, 0xffffff) - 21) < 0.001);
    assert.ok(Math.abs(contrastRatio(0x123456, 0x123456) - 1) < 0.001);
    assert.ok(Math.abs(contrastRatio(0x777777, 0xffffff) - 4.48) < 0.01);
});

test('palette: parses and formats colors', () => {
    assert.equal(parseHexColor('2A6CD4'), 0x2a6cd4);
    assert.equal(parseHexColor(' #2a6cd4 '), 0x2a6cd4);
    for (const malformed of ['', '2A6CD', '2A6CD4FF', 'blue', '-2A6CD', undefined, 5]) {
        assert.equal(parseHexColor(malformed), undefined);
    }
    assert.equal(toHexColor(0x0a00ff), '#0A00FF');
});

test('palette: accent colors replace only their own group', () => {
    const overrides = { error: '#FFFF00', region: 'oops' };
    assert.deepEqual(paletteFor('ERROR', 'light', overrides), derivePalette(0xffff00, 'light'));
    for (const kind of KINDS.filter((candidate) => candidate !== 'ERROR')) {
        assert.equal(paletteFor(kind, 'dark', overrides), DEFAULT_PALETTES[paletteGroupOf(kind)].dark);
    }
});
