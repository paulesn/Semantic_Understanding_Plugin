import { isTwoLineCard, KIND_LABELS, lineCountOf, type SemanticBlock } from '../../core/blocks/models.ts';
import { annotationCategory, type BadgeCategory, badgeTone, type BadgeTone } from '../../core/lang/annotationBadges.ts';
import { collapseWhitespace, trim } from '../../core/text.ts';
import { clipToWidth, splitHeaderAroundSymbol, wrapCommentLines } from '../../core/ui/cardText.ts';
import { type CardPalette, paletteFor, type ThemeKind } from '../../core/ui/palette.ts';
import { advanceOf, type CardFont, measureText } from './cardFont.ts';

/** Appearance shared by all cards of an editor. */
export interface CardStyle {
    readonly font: CardFont;
    readonly isHighContrast: boolean;
    /** Custom accent colors by palette group. */
    readonly accentColors: Readonly<Record<string, unknown>>;
    readonly annotations: 'icons' | 'text' | 'hidden';
    /** Maximum number of lines for the description, without the one for the declaration. */
    readonly maxSummaryLines: number;
    /** Whether long lines of the document may take several lines in the editor. */
    readonly isWrapping: boolean;
    /** SVG source of the icon for a category of annotations. */
    readonly badgeIcon: (category: BadgeCategory) => string;
}

/** Size and state of a single card. */
export interface CardFrame {
    /** Width in pixels. */
    readonly width: number;
    /** Height in lines of the editor. */
    readonly rows: number;
    /** Whether a description is being generated. */
    readonly isBusy: boolean;
    /** Whether the card is unrelated to what the user is looking at. */
    readonly isDimmed: boolean;
}

/** Smallest and largest distance of the right edge of cards from the left edge of the code, in characters. */
const MIN_COLUMNS = 48;
const MAX_COLUMNS = 100;

/** Cards of deeply indented blocks are at least this wide, in characters. */
const MIN_CARD_COLUMNS = 40;

const PADDING = 12;
const GAP = 9;
const BADGE_GAP = 4;
const DIMMED_OPACITY = 0.4;
const MAX_ICONS = 5;
const MAX_TEXT_BADGES = 3;

/** Characters of the text that have to stay visible next to annotations. */
const MIN_TEXT_COLUMNS = 18;

interface SchemeColors {
    readonly muted: string;
    readonly fresh: readonly [fill: string, stroke: string];
    readonly stale: readonly [fill: string, stroke: string];
    readonly chip: readonly [fill: string, stroke: string];
    readonly tones: Readonly<Record<BadgeTone, readonly [fill: string, stroke: string, text: string]>>;
}

const COLORS: Readonly<Record<ThemeKind, SchemeColors>> = {
    light: {
        muted: '#647080',
        fresh: ['#2EA043', '#1E7830'],
        stale: ['#E08B12', '#AA6208'],
        chip: ['#F0F3F8', '#C4CCDA'],
        tones: {
            TEST: ['#DFF5E5', '#70BD86', '#1C6E34'],
            DEPRECATED: ['#FCE8E8', '#D67878', '#A82A2A'],
            ASYNC: ['#EEE6FC', '#9A7ED4', '#5C36A8'],
            TRANSACTION: ['#FEF2DC', '#D6A252', '#985C10'],
            DEFAULT: ['#EAEEF5', '#B2BCCC', '#444E60'],
        },
    },
    dark: {
        muted: '#96A0AF',
        fresh: ['#4CC366', '#78E08C'],
        stale: ['#F5A623', '#FFC860'],
        chip: ['#2E3440', '#4E586A'],
        tones: {
            TEST: ['#233E2C', '#4A8A5C', '#8AE09E'],
            DEPRECATED: ['#442426', '#9C4E52', '#F29696'],
            ASYNC: ['#34284A', '#765CA8', '#C4AEF5'],
            TRANSACTION: ['#44341C', '#9E7638', '#F5C676'],
            DEFAULT: ['#343A46', '#566072', '#BCC6D6'],
        },
    },
};

/** Black and white surfaces with outlines and text in full strength, as in VS Code's own high contrast themes. */
function highContrast(palette: CardPalette, theme: ThemeKind): CardPalette {
    const [surface, ink] = theme === 'dark' ? ['#000000', '#FFFFFF'] : ['#FFFFFF', '#000000'];
    return { background: surface, border: palette.accent, accent: palette.accent, badgeBackground: surface, text: ink };
}

/** Distance of the right edge of all cards from the left edge of the code. They are aligned, whatever their indentation. */
export function rightEdgeOfCards(blocks: readonly SemanticBlock[], indentationOf: (block: SemanticBlock) => number, style: CardStyle): number {
    const character = characterWidth(style);
    const natural = blocks.reduce(
        (edge, block) => Math.max(edge, indentationOf(block) * character + new CardLayout(block, style).naturalWidth()),
        MIN_COLUMNS * character,
    );
    return Math.min(natural, MAX_COLUMNS * character);
}

/** Width of the card for a block indented by `indentation` characters. It may extend beyond the right edge of the others. */
export function cardWidth(rightEdge: number, indentation: number, style: CardStyle): { readonly width: number; readonly isAligned: boolean } {
    const character = characterWidth(style);
    const aligned = rightEdge - indentation * character;
    const minimum = MIN_CARD_COLUMNS * character;
    return { width: Math.max(aligned, minimum), isAligned: aligned >= minimum };
}

/** Number of lines the card of `block` needs for its declaration and description. */
export function wantedRows(block: SemanticBlock, width: number, style: CardStyle): number {
    return new CardLayout(block, style).wantedRows(width);
}

/**
 * Draws the card of `block` as one SVG image per row. Stacked on each other without gaps they look like a single card.
 *
 * All text has a fixed width, which is estimated from the font. That way it never leaves the card, even if the editor's
 * font is missing or differs from what was expected.
 */
export function renderCard(block: SemanticBlock, frame: CardFrame, style: CardStyle, theme: ThemeKind): string[] {
    return new CardLayout(block, style).render(frame, theme);
}

/**
 * Draws an empty row from the middle of a card. It fills the gap between two rows if the line of the document showing the
 * first one is wrapped.
 */
export function renderFiller(block: SemanticBlock, width: number, style: CardStyle, theme: ThemeKind): string {
    return new CardLayout(block, style).renderFiller(width, theme);
}

function characterWidth({ font }: CardStyle): number {
    return advanceOf(font.family) * font.size;
}

interface TextOptions {
    readonly fill: string;
    readonly size?: number;
    readonly isBold?: boolean;
    readonly isItalic?: boolean;
    readonly opacity?: number;
}

/** Text that ends with a muted note on where it comes from. */
interface Description {
    readonly lines: readonly string[];
    readonly note: string;
}

/** Positions in the first row, from left to right. */
interface FirstRow {
    readonly textWidth: number;
    /** Undefined if there are no annotations or not enough space for them. */
    readonly badgesStart: number | undefined;
    readonly busyStart: number;
    readonly countStart: number;
}

/** The parts of one card. Only used for a short time, so its measures are not cached. */
class CardLayout {
    readonly #block: SemanticBlock;
    readonly #style: CardStyle;
    readonly #advance: number;
    /** Size of the text in pills and badges. */
    readonly #smallSize: number;
    readonly #hasDescription: boolean;
    readonly #hasDot: boolean;
    readonly #hasHeader: boolean;

    constructor(block: SemanticBlock, style: CardStyle) {
        this.#block = block;
        this.#style = style;
        this.#advance = advanceOf(style.font.family);
        this.#smallSize = Math.max(Math.round(style.font.size * 0.8), 8);
        this.#hasDescription = block.hasExplicitDescription || block.externalDescriptionSource !== undefined;
        this.#hasDot = block.hasExplicitDescription && block.freshness !== 'UNKNOWN';
        this.#hasHeader = isTwoLineCard(block);
    }

    /** Width at which nothing has to be shortened. */
    naturalWidth(): number {
        const { header = '', summary } = this.#block;
        const badges = this.#badgeWidths().reduce((sum, width) => sum + width, 0);
        const chrome = this.#textStart() + GAP + badges + this.#lineCountWidth() + PADDING;
        const text = this.#measure(collapseWhitespace(summary));
        if (!this.#hasHeader) {
            return chrome + text;
        }
        return Math.max(chrome + this.#measure(collapseWhitespace(header)) + 10, 2 * PADDING + (this.#hasDescription ? text : 0));
    }

    wantedRows(width: number): number {
        const { maxSummaryLines } = this.#style;
        const first = this.#hasHeader ? 1 : 0;
        if (maxSummaryLines === 1 || !this.#hasDescription) {
            return first + 1;
        }
        const available = this.#hasHeader ? width - 2 * PADDING - 2 : this.#fitFirstRow(width, false).textWidth;
        return first + this.#describe(available, maxSummaryLines).lines.length;
    }

    render({ width, rows, isBusy, isDimmed }: CardFrame, theme: ThemeKind): string[] {
        const { lineHeight } = this.#style.font;
        const colors = COLORS[theme];
        const palette = this.#palette(theme);
        const contents: string[] = Array.from({ length: rows }, () => '');
        const add = (row: number, content: string): void => {
            contents[row] = (contents[row] ?? '') + content;
        };

        add(0, this.#freshnessDot(colors));
        add(0, this.#kindPill(palette));
        const { textWidth: available, badgesStart, busyStart, countStart } = this.#fitFirstRow(width, isBusy);
        add(0, badgesStart === undefined ? '' : this.#drawBadges(badgesStart, theme));
        add(0, isBusy ? this.#busyIndicator(busyStart, palette) : '');
        add(0, this.#text(this.#lineCount(), countStart, 0, { fill: colors.muted, size: this.#smallSize, isBold: true }));

        const left = this.#textStart();
        if (!this.#hasHeader) {
            this.#drawDescription(add, 0, left, available, rows, palette, colors, true);
        } else if (rows === 1) {
            add(0, this.#headerAndSummary(left, available, palette, colors));
        } else {
            add(0, this.#header(left, available, palette).content);
            add(0, `<path d="M${PADDING} ${lineHeight - 0.5}H${number(width - PADDING)}" stroke="${palette.border}" stroke-opacity=".4"/>`);
            if (this.#hasDescription) {
                this.#drawDescription(add, 1, PADDING + 2, width - 2 * PADDING - 2, rows - 1, palette, colors, false);
            } else {
                add(1, this.#text('No description', PADDING + 2, 1, { fill: colors.muted, isItalic: true }));
            }
        }

        const frame = this.#frame(width, rows * lineHeight, palette);
        return contents.map((content, row) => this.#image(width, row, frame + content, isDimmed));
    }

    renderFiller(width: number, theme: ThemeKind): string {
        return this.#image(width, 1, this.#frame(width, 3 * this.#style.font.lineHeight, this.#palette(theme)), false);
    }

    #palette(theme: ThemeKind): CardPalette {
        const { isHighContrast, accentColors } = this.#style;
        const palette = paletteFor(this.#block.kind, theme, accentColors);
        return isHighContrast ? highContrast(palette, theme) : palette;
    }

    /** The part of a card that is visible in `row`. */
    #image(width: number, row: number, content: string, isDimmed: boolean): string {
        const { family, size, weight, lineHeight } = this.#style.font;
        const opacity = isDimmed ? ` opacity="${DIMMED_OPACITY}"` : '';
        return (
            `<svg xmlns="http://www.w3.org/2000/svg" width="${number(width)}" height="${lineHeight}" ` +
            `viewBox="0 ${row * lineHeight} ${number(width)} ${lineHeight}" preserveAspectRatio="none">` +
            `<g font-family="${escapeXml(family)}" font-size="${size}" font-weight="${escapeXml(weight)}"${opacity}>${content}</g></svg>`
        );
    }

    #frame(width: number, height: number, { background, border, accent }: CardPalette): string {
        const bottom = height - 1.5;
        return (
            `<rect x=".5" y="1.5" width="${number(width - 1)}" height="${number(height - 3)}" rx="4" fill="${background}" stroke="${border}"/>` +
            `<path d="M5 1H4Q0 1 0 5V${number(bottom - 3.5)}Q0 ${number(bottom + 0.5)} 4 ${number(bottom + 0.5)}H5Z" fill="${accent}"/>`
        );
    }

    #freshnessDot({ fresh, stale }: SchemeColors): string {
        if (!this.#hasDot) {
            return '';
        }
        const [fill, stroke] = this.#block.freshness === 'STALE' ? stale : fresh;
        return `<circle cx="${PADDING + 4}" cy="${number(this.#style.font.lineHeight / 2)}" r="4" fill="${fill}" stroke="${stroke}"/>`;
    }

    #kindPill({ accent, badgeBackground }: CardPalette): string {
        const x = this.#pillStart();
        const label = KIND_LABELS[this.#block.kind];
        const width = this.#measure(label, this.#smallSize) + 10;
        const outline = this.#style.isHighContrast ? accent : undefined;
        return this.#pill(x, width, badgeBackground, outline) + this.#text(label, x + 5, 0, { fill: accent, size: this.#smallSize, isBold: true });
    }

    #pillStart(): number {
        return this.#hasDot ? PADDING + 15 : PADDING;
    }

    /** Left edge of the text next to the pill. */
    #textStart(): number {
        return this.#pillStart() + this.#measure(KIND_LABELS[this.#block.kind], this.#smallSize) + 10 + GAP;
    }

    #lineCount(): string {
        return `${lineCountOf(this.#block)} lines`;
    }

    #lineCountWidth(): number {
        return this.#measure(this.#lineCount(), this.#smallSize);
    }

    #busyWidth(): number {
        return this.#measure('AI', this.#smallSize) + 32;
    }

    /** Pulsing dots, unless the user prefers less motion. */
    #busyIndicator(x: number, { accent, badgeBackground }: CardPalette): string {
        const start = x + this.#busyWidth() - 21;
        const y = number(this.#style.font.lineHeight / 2);
        const dots = [0, 1, 2].map((index) => `<circle class="busy" cx="${number(start + index * 6)}" cy="${y}" r="1.8" fill="${accent}" style="animation-delay:${index * 0.2}s"/>`);
        return (
            '<style>@keyframes pulse{50%{opacity:.2}}@media (prefers-reduced-motion:no-preference){.busy{animation:pulse 1.2s infinite}}</style>' +
            this.#pill(x, this.#busyWidth(), badgeBackground, accent) +
            this.#text('AI', x + 5, 0, { fill: accent, size: this.#smallSize, isBold: true }) +
            dots.join('')
        );
    }

    /** Places what is right-aligned in the first row. Annotations are left out if the text would become too short. */
    #fitFirstRow(width: number, isBusy: boolean): FirstRow {
        const countStart = width - PADDING - this.#lineCountWidth();
        const busyStart = isBusy ? countStart - GAP - this.#busyWidth() : countStart;
        const badgesWidth = this.#badgeWidths().reduce((sum, badge) => sum + badge, 0);
        const badgesStart = busyStart - GAP + BADGE_GAP - badgesWidth;
        const textStart = this.#textStart();
        const minimum = MIN_TEXT_COLUMNS * this.#advance * this.#style.font.size;
        const hasBadges = badgesWidth > 0 && badgesStart - GAP - textStart >= minimum;
        const textEnd = (hasBadges ? badgesStart : busyStart) - GAP;
        return { textWidth: textEnd - textStart, badgesStart: hasBadges ? badgesStart : undefined, busyStart, countStart };
    }

    /** Declaration and as much of the description as fits on the same line. */
    #headerAndSummary(x: number, available: number, palette: CardPalette, colors: SchemeColors): string {
        const summary = this.#hasDescription ? collapseWhitespace(this.#block.summary) : 'No description';
        const wanted = this.#measure(summary) + 2 * GAP;
        const header = this.#header(x, Math.max(available - wanted, this.#hasDescription ? available * 0.55 : available), palette);
        const start = header.end + 2 * GAP;
        const rest = x + available - start;
        if (rest < Math.min(this.#measure(summary), 10 * this.#advance * this.#style.font.size)) {
            return header.content;
        }
        const isItalic = !this.#block.hasExplicitDescription;
        const fill = this.#hasDescription ? palette.text : colors.muted;
        return header.content + this.#text(this.#clip(summary, rest), start, 0, { fill, isItalic });
    }

    /** Declaration with the name of the declared symbol emphasized. */
    #header(x: number, available: number, { text, accent, badgeBackground }: CardPalette): { readonly content: string; readonly end: number } {
        const header = trim(collapseWhitespace(this.#block.header ?? ''));
        const { prefix, symbol, suffix } = splitHeaderAroundSymbol(header, this.#block.symbolName);
        if (symbol === '') {
            const clipped = this.#clip(header, available);
            return { content: this.#text(clipped, x, 0, { fill: text, isBold: true }), end: x + this.#measure(clipped) };
        }
        const { size } = this.#style.font;
        const right = x + available;
        const space = this.#advance * size;
        const secondary = { fill: text, opacity: this.#style.isHighContrast ? 1 : 0.72 };
        let content = '';
        let end = x;
        if (prefix !== '') {
            const clipped = this.#clip(trim(prefix), available);
            content += this.#text(clipped, end, 0, secondary);
            end += this.#measure(clipped) + (prefix.endsWith(' ') ? space * 0.7 : 0);
        }
        if (right - end > 4 * space) {
            const clipped = this.#clip(symbol, right - end - 6);
            const width = this.#measure(clipped) + 6;
            content += this.#pill(end, width, badgeBackground, undefined) + this.#text(clipped, end + 3, 0, { fill: accent, isBold: true });
            end += width + 1;
        }
        const start = end + (suffix.startsWith(' ') ? space * 0.7 : 0);
        if (trim(suffix) !== '' && right - start > 2 * space) {
            const clipped = this.#clip(trim(suffix), right - start);
            content += this.#text(clipped, start, 0, secondary);
            end = start + this.#measure(clipped);
        }
        return { content, end };
    }

    #drawDescription(
        add: (row: number, content: string) => void,
        firstRow: number,
        x: number,
        available: number,
        maxLines: number,
        { text }: CardPalette,
        { muted }: SchemeColors,
        isTitle: boolean,
    ): void {
        const { lines, note } = this.#describe(available, maxLines);
        const isItalic = !this.#block.hasExplicitDescription && this.#hasDescription;
        lines.forEach((line, index) => {
            const row = firstRow + index;
            add(row, this.#text(line, x, row, { fill: text, isItalic, isBold: isTitle && index === 0 && !isItalic }));
            if (note !== '' && index === lines.length - 1) {
                add(row, this.#text(note, x + this.#measure(line) + 2 * this.#advance * this.#style.font.size, row, { fill: muted, isItalic }));
            }
        });
    }

    /** Wraps the description, leaving room for a note on its source if that does not crowd out the text. */
    #describe(available: number, maxLines: number): Description {
        const { summary, description, externalDescriptionSource: source } = this.#block;
        const measure = (text: string): number => this.#measure(text);
        const lines = wrapCommentLines(
            { summary: this.#precut(collapseWhitespace(summary), available * maxLines), description, isDescribed: this.#hasDescription },
            maxLines,
            available,
            measure,
        );
        const note = source === undefined || this.#block.hasExplicitDescription ? '' : `from ${source}`;
        const noteWidth = measure(`  ${note}`);
        if (note === '' || noteWidth > available / 2) {
            return { lines, note: '' };
        }
        return { lines: [...lines.slice(0, -1), this.#clip(lines.at(-1) ?? '', available - noteWidth)], note };
    }

    #drawBadges(start: number, theme: ThemeKind): string {
        const widths = this.#badgeWidths();
        let left = start;
        const drawn = (this.#style.annotations === 'icons' ? this.#icons(theme) : this.#textBadges(theme)).map((draw, index) => {
            const content = draw(left);
            left += widths[index] ?? 0;
            return content;
        });
        return drawn.join('');
    }

    /** Widths of the indicators for annotations, including the gap after each. */
    #badgeWidths(): number[] {
        const { annotations } = this.#style;
        if (annotations === 'hidden') {
            return [];
        }
        const labelWidth = (label: string, padding: number): number => this.#measure(label, this.#smallSize) + 2 * padding + BADGE_GAP;
        if (annotations === 'text') {
            return this.#badgeLabels().map((label) => labelWidth(label, 5));
        }
        const categories = this.#categories();
        const icons = categories.slice(0, MAX_ICONS).map(() => this.#pillHeight() + 2 + BADGE_GAP);
        return categories.length > MAX_ICONS ? [...icons, labelWidth(`+${categories.length - MAX_ICONS}`, 4)] : icons;
    }

    #categories(): BadgeCategory[] {
        const { badges, rawAnnotations } = this.#block;
        return [...new Set(badges.map((compact, index) => annotationCategory({ compact, full: rawAnnotations[index] ?? compact })))];
    }

    #badgeLabels(): string[] {
        const { badges } = this.#block;
        const labels = badges.slice(0, MAX_TEXT_BADGES).map((badge) => this.#clip(badge, 24 * this.#advance * this.#smallSize, this.#smallSize));
        return badges.length > MAX_TEXT_BADGES ? [...labels, `+${badges.length - MAX_TEXT_BADGES}`] : labels;
    }

    /** One chip per category of annotations. */
    #icons(theme: ThemeKind): ((x: number) => string)[] {
        const [fill, stroke] = COLORS[theme].chip;
        const height = this.#pillHeight();
        const size = Math.min(height - 2, 14);
        const top = (this.#style.font.lineHeight - size) / 2;
        const categories = this.#categories();
        const icons = categories.slice(0, MAX_ICONS).map((category) => (x: number): string => {
            const icon = this.#style.badgeIcon(category).replace(
                /^[^]*?<svg\b[^>]*>/,
                `<svg x="${number(x + (height + 2 - size) / 2)}" y="${number(top)}" width="${size}" height="${size}" viewBox="0 0 14 14" fill="none">`,
            );
            return this.#pill(x, height + 2, fill, stroke) + icon;
        });
        return categories.length > MAX_ICONS ? [...icons, this.#textBadge(`+${categories.length - MAX_ICONS}`, 4, COLORS[theme].tones.DEFAULT)] : icons;
    }

    #textBadges(theme: ThemeKind): ((x: number) => string)[] {
        const { tones } = COLORS[theme];
        return this.#badgeLabels().map((label, index) => this.#textBadge(label, 5, tones[badgeTone(this.#block.badges[index] ?? '')]));
    }

    #textBadge(label: string, padding: number, [fill, stroke, text]: readonly [string, string, string]): (x: number) => string {
        const width = this.#measure(label, this.#smallSize) + 2 * padding;
        return (x) => this.#pill(x, width, fill, stroke) + this.#text(label, x + padding, 0, { fill: text, size: this.#smallSize, isBold: true });
    }

    #pillHeight(): number {
        const { lineHeight, size } = this.#style.font;
        return Math.min(lineHeight - 5, size + 6);
    }

    /** Rounded background in the first row. */
    #pill(x: number, width: number, fill: string, stroke: string | undefined): string {
        const height = this.#pillHeight();
        const y = (this.#style.font.lineHeight - height) / 2;
        const outline = stroke === undefined ? '' : ` stroke="${stroke}"`;
        return `<rect x="${number(x)}" y="${number(y)}" width="${number(width)}" height="${height}" rx="3" fill="${fill}"${outline}/>`;
    }

    #text(text: string, x: number, row: number, { fill, size, isBold, isItalic, opacity }: TextOptions): string {
        const { font } = this.#style;
        const fontSize = size ?? font.size;
        const baseline = (row + 0.5) * font.lineHeight + fontSize * 0.345;
        const attributes = [
            `x="${number(x)}"`,
            `y="${number(baseline)}"`,
            `textLength="${number(this.#measure(text, fontSize))}"`,
            `fill="${fill}"`,
            size === undefined ? '' : `font-size="${size}"`,
            isBold === true ? 'font-weight="bold"' : '',
            isItalic === true ? 'font-style="italic"' : '',
            opacity === undefined || opacity === 1 ? '' : `fill-opacity="${opacity}"`,
        ];
        return text === '' ? '' : `<text ${attributes.filter((attribute) => attribute !== '').join(' ')}>${escapeXml(text)}</text>`;
    }

    #clip(text: string, available: number, size = this.#style.font.size): string {
        return clipToWidth(this.#precut(text, available), available, (part) => this.#measure(part, size));
    }

    /** Drops what is far beyond the given width, because measuring very long text takes its time. */
    #precut(text: string, available: number): string {
        const characters = Math.ceil(Math.max(available, 0) / (this.#advance * this.#smallSize)) + 8;
        return text.length > 2 * characters ? text.slice(0, 2 * characters) : text;
    }

    #measure(text: string, size = this.#style.font.size): number {
        return measureText(text, size, this.#advance);
    }
}

/** Formats a coordinate with as many decimals as matter. */
function number(value: number): string {
    return String(Math.round(value * 100) / 100);
}

const ENTITIES: Readonly<Record<string, string>> = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };

/** Escapes text for use in XML content and attributes. Characters that XML does not allow are dropped. */
export function escapeXml(text: string): string {
    return text
        .replace(/[\0-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f\ufffe\uffff]|\p{Surrogate}/gu, '')
        .replace(/[&<>"']/g, (char) => ENTITIES[char] ?? '');
}
