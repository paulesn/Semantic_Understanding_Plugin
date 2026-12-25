import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import * as vscode from 'vscode';
import { type BadgeCategory, badgeIconPath } from '../../core/lang/annotationBadges.ts';
import { readSettings } from '../../settings/config.ts';
import { lineHeightOf } from './cardFont.ts';
import type { CardStyle } from './cardSvg.ts';

const IS_MAC = process.platform === 'darwin';
const DEFAULT_FONT_SIZE = IS_MAC ? 12 : 14;

/** Reads the appearance of cards from the settings in effect for `document` and the current color theme. */
export function readCardStyle(document: vscode.TextDocument, icons: BadgeIcons): CardStyle {
    const editor = vscode.workspace.getConfiguration('editor', document);
    const number = (key: string, fallback: number): number => {
        const value = editor.get<unknown>(key);
        return typeof value === 'number' && Number.isFinite(value) ? value : fallback;
    };
    const { cards } = readSettings(document);
    const size = Math.min(Math.max(number('fontSize', 0) || DEFAULT_FONT_SIZE, 6), 100);
    const { kind } = vscode.window.activeColorTheme;
    return {
        font: {
            family: editor.get<string>('fontFamily', '').trim() || 'monospace',
            size,
            weight: String(editor.get<unknown>('fontWeight', 'normal')),
            lineHeight: lineHeightOf(number('lineHeight', 0), size, IS_MAC),
            letterSpacing: number('letterSpacing', 0),
        },
        isHighContrast: kind === vscode.ColorThemeKind.HighContrast || kind === vscode.ColorThemeKind.HighContrastLight,
        accentColors: cards.accentColors,
        annotations: cards.annotations,
        maxSummaryLines: cards.maxSummaryLines,
        isWrapping: editor.get('wordWrap', 'off') !== 'off',
        badgeIcon: (category) => icons.get(category),
    };
}

/** Whether `event` changes anything `readCardStyle` returns. */
export function affectsCardStyle(event: vscode.ConfigurationChangeEvent): boolean {
    const editorSettings = ['fontFamily', 'fontSize', 'fontWeight', 'lineHeight', 'letterSpacing', 'wordWrap'].map((key) => `editor.${key}`);
    return ['semanticUnderstanding.cards', ...editorSettings].some((section) => event.affectsConfiguration(section));
}

/** SVG sources of the icons shipped with the extension. */
export class BadgeIcons {
    readonly #directory: string;
    readonly #icons = new Map<BadgeCategory, string>();

    constructor(extensionDirectory: string) {
        this.#directory = extensionDirectory;
    }

    get(category: BadgeCategory): string {
        let icon = this.#icons.get(category);
        if (icon === undefined) {
            icon = readFileSync(join(this.#directory, badgeIconPath(category)), 'utf8').replace(/>\s+</g, '><').trim();
            this.#icons.set(category, icon);
        }
        return icon;
    }
}
