import type { SemanticBlockKind } from '../blocks/models.ts';

/** Whether a color is for a light or a dark theme. High contrast themes use the matching one. */
export type ThemeKind = 'light' | 'dark';

/** Colors of a collapsed card as `#RRGGBB`. */
export interface CardPalette {
    readonly background: string;
    readonly border: string;
    readonly accent: string;
    readonly badgeBackground: string;
    readonly text: string;
}

/** Block kinds sharing one card color, by the group's name in the `semanticUnderstanding.cards.accentColors` setting. */
export const PALETTE_GROUPS = {
    functionAndStep: ['STEP', 'FUNCTION'],
    typeAndImpl: ['IMPL', 'TYPE'],
    flowAndValidation: ['VALIDATION', 'CONTROL_FLOW', 'PREPROCESSOR'],
    loopIoAndResource: ['IO', 'LOOP', 'RESOURCE'],
    error: ['ERROR'],
    closureAsyncAndTransform: ['TRANSFORM', 'CLOSURE', 'ASYNC', 'DSL'],
    region: ['REGION'],
} as const satisfies Readonly<Record<string, readonly SemanticBlockKind[]>>;

export type PaletteGroup = keyof typeof PALETTE_GROUPS;

const GROUPS_BY_KIND: ReadonlyMap<SemanticBlockKind, PaletteGroup> = new Map(
    (Object.keys(PALETTE_GROUPS) as PaletteGroup[]).flatMap((group) => PALETTE_GROUPS[group].map((kind) => [kind, group] as const)),
);

/** The palette group painting blocks of `kind`. */
export function paletteGroupOf(kind: SemanticBlockKind): PaletteGroup {
    return GROUPS_BY_KIND.get(kind) ?? 'functionAndStep';
}

function palette(background: string, border: string, accent: string, badgeBackground: string, text: string): CardPalette {
    return { background, border, accent, badgeBackground, text };
}

/** Built-in palettes. */
export const DEFAULT_PALETTES: Readonly<Record<PaletteGroup, Readonly<Record<ThemeKind, CardPalette>>>> = {
    functionAndStep: {
        light: palette('#ECF4FF', '#AFCDF5', '#2A6CD4', '#D6E6FC', '#18263C'),
        dark: palette('#233044', '#3E5C8A', '#66A3FF', '#2E4363', '#E0EBFA'),
    },
    typeAndImpl: {
        light: palette('#EBF6FA', '#A2D2E2', '#1880A0', '#D4ECF4', '#14303A'),
        dark: palette('#20343E', '#36667A', '#4EBADC', '#2A4A58', '#D8F0F8'),
    },
    flowAndValidation: {
        light: palette('#FFF6E6', '#F0CC8C', '#C87A12', '#FCE9C6', '#3C2A10'),
        dark: palette('#40321E', '#8A6632', '#F5B248', '#564224', '#F8EBD2'),
    },
    loopIoAndResource: {
        light: palette('#EAF9F0', '#A2DEBA', '#208E52', '#D0F0DC', '#143824'),
        dark: palette('#203C2E', '#367654', '#56CC8A', '#28523C', '#D8F5E4'),
    },
    error: {
        light: palette('#FEEEEE', '#F0AFAF', '#CC3636', '#FAD6D6', '#441418'),
        dark: palette('#442428', '#8E4048', '#F56C73', '#5C2E34', '#FAE0E2'),
    },
    closureAsyncAndTransform: {
        light: palette('#F4EEFF', '#CDB4F5', '#7C44D4', '#E6D8FC', '#2C1848'),
        dark: palette('#342848', '#664A94', '#B284FF', '#463464', '#EBE0FC'),
    },
    region: {
        light: palette('#F2F4F7', '#C4CAD4', '#5C687A', '#E0E4EB', '#262C36'),
        dark: palette('#2E323A', '#545C6A', '#98A4B8', '#3E444E', '#E0E4EC'),
    },
};

/**
 * Returns the colors of a card for `kind`. A valid accent color in `accentOverrides` (group name to `#RRGGBB`) replaces the
 * built-in palette of its group by one derived from the accent.
 */
export function paletteFor(
    kind: SemanticBlockKind,
    theme: ThemeKind,
    accentOverrides: Readonly<Record<string, unknown>> = {},
): CardPalette {
    const group = paletteGroupOf(kind);
    const accent = parseHexColor(accentOverrides[group]);
    return accent === undefined ? DEFAULT_PALETTES[group][theme] : derivePalette(accent, theme);
}

/** Parses an `RRGGBB` color, optionally prefixed with `#`, or returns `undefined` if `color` is malformed. */
export function parseHexColor(color: unknown): number | undefined {
    const digits = typeof color === 'string' ? /^#?([0-9a-fA-F]{6})$/.exec(color.trim())?.[1] : undefined;
    return digits === undefined ? undefined : Number.parseInt(digits, 16);
}

/** Formats a `0xRRGGBB` color as `#RRGGBB`. */
export function toHexColor(color: number): string {
    return `#${color.toString(16).toUpperCase().padStart(6, '0')}`;
}

const WHITE = 0xffffff;
const BLACK = 0x000000;

/** Accent-colored badge labels are regular text. */
const ACCENT_CONTRAST = 4.5;

/** Above the usual 4.5 because secondary card text is painted translucently. */
const TEXT_CONTRAST = 7;
const BORDER_CONTRAST = 1.3;
const BADGE_CONTRAST = 1.1;
const CONTRAST_STEPS = 20;

/** Luminance at which black and white are equally distinguishable from a surface. */
const MID_LUMINANCE = 0.179;

/** Colors and shares of the theme's own colors in the palette derived from an accent. */
const THEMES = {
    light: { base: WHITE, ink: BLACK, background: 0.9, badge: 0.8, border: 0.6, text: 0.75 },
    dark: { base: 0x1e1f22, ink: WHITE, background: 0.82, badge: 0.7, border: 0.5, text: 0.85 },
} as const;

/**
 * Derives a readable palette from a single `0xRRGGBB` accent color.
 *
 * Surfaces are tints of the accent over the theme's base color. Colors that carry text or outline a surface are then
 * moved towards black (light theme) or white (dark theme) until they reach a minimum WCAG contrast, so that even white,
 * black, or saturated yellow accents give a legible card.
 */
export function derivePalette(accent: number, theme: ThemeKind): CardPalette {
    const { base, ink, ...tints } = THEMES[theme];
    const background = mix(accent, base, tints.background);
    const badge = ensureContrast(mix(accent, base, tints.badge), background, BADGE_CONTRAST);
    return palette(
        toHexColor(background),
        toHexColor(ensureContrast(mix(accent, base, tints.border), background, BORDER_CONTRAST)),
        toHexColor(ensureContrast(accent, badge, ACCENT_CONTRAST)),
        toHexColor(badge),
        toHexColor(ensureContrast(mix(accent, ink, tints.text), badge, TEXT_CONTRAST)),
    );
}

/** WCAG 2 contrast ratio between two `0xRRGGBB` colors, from 1 (identical) to 21 (black on white). */
export function contrastRatio(first: number, second: number): number {
    const a = luminance(first);
    const b = luminance(second);
    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
}

/** Moves `color` away from `surface` in small steps until their contrast reaches `ratio`, or to black or white. */
function ensureContrast(color: number, surface: number, ratio: number): number {
    const target = luminance(surface) > MID_LUMINANCE ? BLACK : WHITE;
    for (let step = 0; step <= CONTRAST_STEPS; step++) {
        const candidate = mix(color, target, step / CONTRAST_STEPS);
        if (contrastRatio(candidate, surface) >= ratio) {
            return candidate;
        }
    }
    return target;
}

/** Linear blend per sRGB channel; `amount` is the share of `other`. */
function mix(color: number, other: number, amount: number): number {
    const channel = (shift: number): number => {
        const from = (color >> shift) & 0xff;
        const to = (other >> shift) & 0xff;
        return Math.round(from + (to - from) * amount) << shift;
    };
    return channel(16) | channel(8) | channel(0);
}

function luminance(color: number): number {
    const channel = (shift: number): number => {
        const value = ((color >> shift) & 0xff) / 255;
        return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
    };
    return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0);
}
