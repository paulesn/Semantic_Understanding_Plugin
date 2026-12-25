import * as vscode from 'vscode';
import type { PaneFont } from './protocol.ts';
import { effectiveLensHeight, effectiveLineHeight } from './viewLayout.ts';
import type { EditorWidths, WrapSettings } from './wordWrap.ts';

/** Height of VS Code's breadcrumbs, which only editors of files have. */
const BREADCRUMBS_HEIGHT = 22;

/** Characters before and after which VS Code breaks lines. These settings exist, but their default values are not published. */
const BREAK_BEFORE = '([{\u2018\u201c\u3008\u300a\u300c\u300e\u3010\u3014\uff08\uff3b\uff5b\uff62£¥\uff04\uffe1\uffe5+\uff0b';
const BREAK_AFTER =
    ' \t})]?|/&.,;¢°\u2032\u2033\u2030\u2103\u3001\u3002\uff61\uff64\uffe0\uff0c\uff0e\uff1a\uff1b\uff1f\uff01\uff05\u30fb\uff65' +
    '\u31f0\u31f1\u31f2\u31f3\u31f4\u31f5\u31f6\u31f7\u31f8\u31f9\u31fa\u31fb\u31fc\u31fd\u31fe\u31ff\u3005\u303b' +
    '\uff67\uff68\uff69\uff6a\uff6b\uff6c\uff6d\uff6e\uff6f\uff70\u201d\u3009\u300b\u300d\u300f\u3011\u3015\uff09\uff3d\uff5d\uff63';

const DEFAULT_FONT_SIZE = process.platform === 'darwin' ? 12 : 14;

/** Settings of an editor that decide on where its lines are. */
export interface EditorSettings {
    readonly font: PaneFont;
    readonly lineHeight: number;
    readonly paddingTop: number;
    /** Height of the code lenses above a line, or 0 if they are switched off. */
    readonly lensHeight: number;
    readonly headerHeight: number;
    readonly scrollBeyondLastLine: boolean;
    /** Height of the horizontal scroll bar, which is only there if a line is too long for the editor. */
    readonly scrollBarHeight: number;
    /** Lines VS Code keeps between the top of the editor and a line it was asked to reveal there. */
    readonly linesAboveRevealed: number;
    /** `editor.wordWrap`. The user may have toggled it for a single editor, which extensions cannot know. */
    readonly wordWrap: 'off' | 'on' | 'wordWrapColumn' | 'bounded';
    readonly wordWrapColumn: number;
    readonly wrapping: WrapSettings;
    readonly widths: Omit<EditorWidths, 'groupWidth' | 'characterWidth' | 'lineCount'>;
}

/**
 * Reads the settings in effect for `editor`, including those for its language.
 *
 * Font zoom ("Editor Font Zoom In", Ctrl + mouse wheel) is not a setting and is not reported to extensions: after it,
 * the pane keeps the configured size, and its rows no longer match.
 */
export function readEditorSettings({ document, options }: vscode.TextEditor): EditorSettings {
    const config = vscode.workspace.getConfiguration('editor', document);
    const number = (key: string, fallback: number): number => {
        const value = config.get<unknown>(key);
        return typeof value === 'number' && Number.isFinite(value) ? value : fallback;
    };
    const fontSize = Math.min(Math.max(number('fontSize', 0) || DEFAULT_FONT_SIZE, 6), 100);
    const lineHeight = effectiveLineHeight({ fontSize, lineHeight: number('lineHeight', 0) }, process.platform === 'darwin');
    const tabSize = typeof options.tabSize === 'number' ? options.tabSize : 4;
    const stickyLines = config.get('stickyScroll.enabled', true) ? number('stickyScroll.maxLineCount', 5) : 0;
    const hasLineNumbers = config.get<string>('lineNumbers', 'on') !== 'off';
    return {
        font: {
            family: config.get('fontFamily', 'monospace'),
            size: fontSize,
            weight: String(config.get<string | number>('fontWeight', 'normal')),
            features: fontFeatures(config.get<unknown>('fontLigatures')),
            letterSpacing: number('letterSpacing', 0),
            tabSize,
        },
        lineHeight,
        paddingTop: Math.max(number('padding.top', 0), 0),
        lensHeight: config.get('codeLens', true) ? effectiveLensHeight(fontSize, lineHeight, number('codeLensFontSize', 0)) : 0,
        headerHeight: hasBreadcrumbs(document) ? BREADCRUMBS_HEIGHT : 0,
        scrollBeyondLastLine: config.get('scrollBeyondLastLine', true),
        scrollBarHeight: config.get<string>('scrollbar.horizontal', 'auto') === 'hidden' ? 0 : number('scrollbar.horizontalScrollbarSize', 12),
        linesAboveRevealed: Math.max(number('cursorSurroundingLines', 0), stickyLines),
        wordWrap: config.get<EditorSettings['wordWrap']>('wordWrap', 'off'),
        wordWrapColumn: number('wordWrapColumn', 80),
        wrapping: {
            tabSize,
            wrappingIndent: config.get<WrapSettings['wrappingIndent']>('wrappingIndent', 'same'),
            wordBreak: config.get<WrapSettings['wordBreak']>('wordBreak', 'normal'),
            breakBefore: config.get('wordWrapBreakBeforeCharacters', BREAK_BEFORE),
            breakAfter: config.get('wordWrapBreakAfterCharacters', BREAK_AFTER),
        },
        widths: {
            lineHeight,
            hasGlyphMargin: config.get('glyphMargin', true),
            hasLineNumbers,
            hasFoldingControls: config.get('folding', true) && config.get<string>('showFoldingControls', 'mouseover') !== 'never',
            hasMinimap: config.get('minimap.enabled', true),
            minimapMaxColumn: number('minimap.maxColumn', 120),
            scrollBarWidth: number('scrollbar.verticalScrollbarSize', 14),
        },
    };
}

/** Whether `event` changes anything `readEditorSettings` returns. */
export function affectsEditorSettings(event: vscode.ConfigurationChangeEvent): boolean {
    return ['editor', 'breadcrumbs', 'workbench.editor.showTabs'].some((section) => event.affectsConfiguration(section));
}

/** With a single tab per group, the breadcrumbs are a part of the title bar, which the pane has as well. */
function hasBreadcrumbs({ uri }: vscode.TextDocument): boolean {
    const breadcrumbs = vscode.workspace.getConfiguration('breadcrumbs', uri);
    return (
        breadcrumbs.get('enabled', true) &&
        (uri.scheme !== 'untitled' || breadcrumbs.get('showInUntitledFiles', false)) &&
        vscode.workspace.getConfiguration('workbench.editor').get('showTabs') !== 'single'
    );
}

/** `editor.fontLigatures` is either a switch or a value for the CSS property `font-feature-settings`. */
function fontFeatures(ligatures: unknown): string {
    if (typeof ligatures === 'string' && ligatures !== '' && ligatures !== 'true' && ligatures !== 'false') {
        return ligatures;
    }
    return ligatures === true || ligatures === 'true' ? '"liga" on, "calt" on' : '"liga" off, "calt" off';
}
