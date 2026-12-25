/** Font of the code editor in pixels, as far as it matters for the size of cards and the text in them. */
export interface CardFont {
    /** CSS value of `font-family`. */
    readonly family: string;
    readonly size: number;
    /** CSS value of `font-weight`. */
    readonly weight: string;
    readonly lineHeight: number;
    readonly letterSpacing: number;
}

/** Width of the characters of most monospaced fonts, relative to the font size. */
const DEFAULT_ADVANCE = 0.602;

/** Widespread fonts that are noticeably narrower or wider than that. */
const ADVANCES: readonly (readonly [name: string, advance: number])[] = [
    ['consolas', 0.55],
    ['cascadia', 0.586],
    ['ubuntu mono', 0.5],
    ['ubuntu sans mono', 0.5],
    ['inconsolata', 0.5],
    ['iosevka', 0.5],
    ['anonymous pro', 0.545],
    ['sf mono', 0.618],
    ['sfmono', 0.618],
    ['monaspace', 0.62],
];

/** Characters that take the width of the font size: East Asian scripts and emoji. */
const WIDE = /[\u1100-\u115f\u2e80-\u303e\u3041-\ua4cf\uac00-\ud7a3\uf900-\ufaff\ufe30-\ufe6f\uff00-\uff60\uffe0-\uffe6\u{20000}-\u{3fffd}]|\p{Emoji_Presentation}/u;
const ZERO_WIDTH = /[\p{Mark}\p{Format}\ufe0f]/u;
const SIMPLE_TEXT = /^[\x20-\x7e]*$/;

/** Width of a character in the font `family` relative to the font size, judging by the first font in the list. */
export function advanceOf(family: string): number {
    const first = (family.split(',')[0] ?? '').replace(/["']/g, '').trim().toLowerCase();
    return ADVANCES.find(([name]) => first.startsWith(name))?.[1] ?? DEFAULT_ADVANCE;
}

/** Estimated width of `text` in pixels at the given font size. */
export function measureText(text: string, fontSize: number, advance: number): number {
    if (SIMPLE_TEXT.test(text)) {
        return text.length * advance * fontSize;
    }
    let width = 0;
    for (const char of text) {
        width += WIDE.test(char) ? Math.max(1, advance) : ZERO_WIDTH.test(char) ? 0 : advance;
    }
    return width * fontSize;
}

const MIN_LINE_HEIGHT = 8;

/** The line height in pixels that VS Code derives from the setting `editor.lineHeight`. */
export function lineHeightOf(setting: number, fontSize: number, isMac: boolean): number {
    let height = setting;
    if (height === 0) {
        height = (isMac ? 1.5 : 1.35) * fontSize;
    } else if (height < MIN_LINE_HEIGHT) {
        height *= fontSize;
    }
    return Math.max(Math.round(height), MIN_LINE_HEIGHT);
}
