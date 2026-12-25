import * as vscode from 'vscode';
import type { SemanticBlock } from '../../core/blocks/models.ts';
import type { ThemeKind } from '../../core/ui/palette.ts';
import { type CardFrame, type CardStyle, renderCard, renderFiller } from './cardSvg.ts';

/** A card and where to paint it. */
export interface PaintedCard {
    readonly block: SemanticBlock;
    /** Line of the first row. The other rows are on the lines below. */
    readonly line: number;
    /** Characters by which the block is indented. */
    readonly indentation: number;
    /** Distance of the right edge from the left edge of the code in pixels, unless it is not aligned with other cards. */
    readonly rightEdge: number | undefined;
    readonly frame: CardFrame;
}

/** Number of card images kept for scrolling back and forth. */
const MAX_CACHED_CARDS = 400;

/**
 * Paints cards over lines of code.
 *
 * Extensions cannot draw into editors, but decorations can hide the text of a line and put an image before it. VS Code
 * copies the value of `textDecoration` into a style sheet as it is, which allows for all the other properties needed here.
 */
export class CardPainter {
    /** Hides the code below a card and the "..." VS Code shows after folded lines. */
    readonly #hiddenCode = vscode.window.createTextEditorDecorationType({
        textDecoration: 'none; display: none; & ~ .inline-folded { display: none; }',
        rangeBehavior: vscode.DecorationRangeBehavior.ClosedClosed,
    });
    /**
     * Images are sized in units of the actual line height and character width. So rows have no gaps between them and are
     * aligned with the code whatever the font, even if it was zoomed, which extensions are not told about. The shadow
     * extends the background over the highlight that VS Code gives to lines with a fold.
     */
    readonly #row = vscode.window.createTextEditorDecorationType({
        before: {
            contentText: '',
            textDecoration: [
                'none',
                'display: inline-block',
                'vertical-align: top',
                'height: 1lh',
                'cursor: pointer',
                'background: var(--vscode-editor-background) 0 0 / 100% 100% no-repeat',
                'box-shadow: 0 0 0 100vmax var(--vscode-editor-background)',
                'clip-path: inset(0 -100vmax)',
            ].join('; '),
        },
        // Only used for lines that may be wrapped, see `renderFiller`. It is covered by the next row if there is no gap.
        after: {
            contentText: '',
            textDecoration: 'none; position: absolute; left: 0; top: 1lh; height: 1lh; z-index: -1; background: 0 0 / 100% 100% no-repeat',
        },
        rangeBehavior: vscode.DecorationRangeBehavior.ClosedClosed,
    });
    /** What was painted last in each editor. */
    readonly #painted = new WeakMap<vscode.TextEditor, { readonly version: number; readonly rows: readonly vscode.DecorationOptions[] }>();
    /** Recently painted rows by everything their appearance depends on; the oldest ones first. */
    readonly #cache = new Map<string, readonly vscode.DecorationInstanceRenderOptions[]>();

    dispose(): void {
        this.#hiddenCode.dispose();
        this.#row.dispose();
    }

    /** Replaces the cards shown in `editor`. */
    paint(editor: vscode.TextEditor, cards: readonly PaintedCard[], style: CardStyle): void {
        const hidden: vscode.Range[] = [];
        const rows: vscode.DecorationOptions[] = [];
        for (const card of cards) {
            for (const [index, renderOptions] of this.#rowsOf(card, style).entries()) {
                const line = card.line + index;
                if (line < editor.document.lineCount) {
                    hidden.push(editor.document.lineAt(line).range);
                    rows.push({ range: new vscode.Range(line, 0, line, 0), renderOptions });
                }
            }
        }
        const { version } = editor.document;
        const before = this.#painted.get(editor);
        const isUnchanged =
            before?.version === version &&
            before.rows.length === rows.length &&
            rows.every(({ range, renderOptions }, index) => {
                const other = before.rows[index];
                return other?.renderOptions === renderOptions && other?.range.isEqual(range) === true;
            });
        if (!isUnchanged) {
            editor.setDecorations(this.#row, rows);
            editor.setDecorations(this.#hiddenCode, hidden);
            this.#painted.set(editor, { version, rows });
        }
    }

    /** Removes all cards from `editor`. */
    clear(editor: vscode.TextEditor): void {
        this.#painted.delete(editor);
        editor.setDecorations(this.#row, []);
        editor.setDecorations(this.#hiddenCode, []);
    }

    #rowsOf({ block, indentation, rightEdge, frame }: PaintedCard, style: CardStyle): readonly vscode.DecorationInstanceRenderOptions[] {
        const { font, isHighContrast, accentColors, annotations, maxSummaryLines, isWrapping } = style;
        const { kind, summary, description, header, symbolName, badges, rawAnnotations, freshness, hasExplicitDescription } = block;
        const key = JSON.stringify([
            [indentation, rightEdge, frame, font, isHighContrast, accentColors, annotations, maxSummaryLines, isWrapping],
            [kind, summary, maxSummaryLines > 1 ? description : '', header, symbolName, badges, rawAnnotations],
            [freshness, hasExplicitDescription, block.externalDescriptionSource, block.endLine - block.startLine],
        ]);
        const rows = this.#cache.get(key) ?? this.#render(block, indentation, rightEdge, frame, style);
        this.#cache.delete(key);
        this.#cache.set(key, rows);
        if (this.#cache.size > MAX_CACHED_CARDS) {
            this.#cache.delete(this.#cache.keys().next().value ?? '');
        }
        return rows;
    }

    #render(block: SemanticBlock, indentation: number, rightEdge: number | undefined, frame: CardFrame, style: CardStyle): vscode.DecorationInstanceRenderOptions[] {
        const { lineHeight, letterSpacing } = style.font;
        const left = `(${indentation} * (1ch + ${letterSpacing}px))`;
        const width = rightEdge === undefined ? `${frame.width / lineHeight} * 1lh` : `${rightEdge / lineHeight} * 1lh - ${left}`;
        const attachment = (svg: string): vscode.ThemableDecorationAttachmentRenderOptions => {
            const image = `url("data:image/svg+xml;base64,${Buffer.from(svg).toString('base64')}")`;
            const properties = [`margin-left: calc${left}`, `width: calc(${width})`, `background-image: ${image}`];
            return { contentText: '', textDecoration: ['none', ...properties].join('; ') };
        };
        const rowsFor = (theme: ThemeKind): vscode.ThemableDecorationInstanceRenderOptions[] => {
            const filler = style.isWrapping ? attachment(renderFiller(block, frame.width, style, theme)) : undefined;
            return renderCard(block, frame, style, theme).map((svg, row) => ({
                before: attachment(svg),
                ...(filler !== undefined && row < frame.rows - 1 && { after: filler }),
            }));
        };
        const light = rowsFor('light');
        const dark = rowsFor('dark');
        return light.map((options, index) => ({ light: options, dark: dark[index] ?? options }));
    }
}
