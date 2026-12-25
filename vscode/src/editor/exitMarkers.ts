import * as vscode from 'vscode';
import { exitIconPath, type ExitMarker, exitTooltip, groupExitPoints } from '../core/exits/grouping.ts';
import { EXIT_KIND_ORDER, type ExitPoint, type ExitPointKind } from '../core/exits/models.ts';
import type { SourceText } from '../core/source.ts';
import type { Services } from '../services.ts';
import { affectsSettings, readSettings } from '../settings/config.ts';
import { EXIT_COLORS, exitKeyword, markersBesideCards } from './exits/markers.ts';
import { toggleSetting } from './toggleSetting.ts';

/** The icons come with a margin of their own. This way they grow with the font. */
const ICON_SIZE = 'contain';

/** Opacity of the marks in the overview ruler, as the last two digits of a color. */
const RULER_ALPHA = '59';

type Decorations = ReadonlyMap<vscode.TextEditorDecorationType, vscode.DecorationOptions[]>;

/** Registers the gutter icons on lines where control flow leaves early, and the command switching them on and off. */
export function registerExitMarkers(services: Services): vscode.Disposable {
    return new ExitMarkers(services);
}

class ExitMarkers implements vscode.Disposable {
    readonly #services: Services;
    readonly #icons: ReadonlyMap<ExitPointKind, vscode.TextEditorDecorationType>;
    /** Carries the explanations, since VS Code does not let extensions add any to gutter icons. */
    readonly #hovers = vscode.window.createTextEditorDecorationType({ rangeBehavior: vscode.DecorationRangeBehavior.ClosedClosed });
    /** Kinds of decorations present in each editor. */
    readonly #used = new WeakMap<vscode.TextEditor, ReadonlySet<vscode.TextEditorDecorationType>>();
    readonly #subscriptions: vscode.Disposable;

    constructor(services: Services) {
        this.#services = services;
        this.#icons = new Map(EXIT_KIND_ORDER.map((kind) => [kind, createIcon(kind, services.context.extensionUri)]));
        const updateAll = (): void => vscode.window.visibleTextEditors.forEach((editor) => this.#update(editor));
        const updateDocument = (document: vscode.TextDocument): void =>
            vscode.window.visibleTextEditors.filter((editor) => editor.document === document).forEach((editor) => this.#update(editor));
        this.#subscriptions = vscode.Disposable.from(
            this.#hovers,
            ...this.#icons.values(),
            services.analysis.onDidChange(updateDocument),
            services.cards.onDidChange((editor) => this.#update(editor)),
            vscode.window.onDidChangeVisibleTextEditors(updateAll),
            // Also sent when a document gets another language, which may not be supported
            vscode.workspace.onDidCloseTextDocument(updateDocument),
            vscode.workspace.onDidChangeConfiguration((event) => {
                if (affectsSettings(event, 'exitPoints')) {
                    updateAll();
                }
            }),
            vscode.commands.registerCommand('semanticUnderstanding.toggleExitPoints', () => toggleSetting('exitPoints.enabled')),
        );
        updateAll();
    }

    dispose(): void {
        this.#subscriptions.dispose();
    }

    #update(editor: vscode.TextEditor): void {
        const { document } = editor;
        const analysis = this.#services.analysis.peek(document);
        const { enabled, showSuspensionPoints } = readSettings(document).exitPoints;
        if (!enabled || analysis === undefined) {
            this.#decorate(editor, new Map());
        } else if (analysis.version === document.version) {
            const markers = groupExitPoints(analysis.exitPoints, showSuspensionPoints);
            const cards = this.#services.cards.collapsedBlocks(editor);
            this.#decorate(editor, this.#decorationsFor(markersBesideCards(markers, cards), analysis.source));
        }
        // Until an edited document has been analyzed again, VS Code moves the markers along with the text
    }

    #decorationsFor(markers: readonly ExitMarker[], source: SourceText): Decorations {
        const hovers = markers
            .flatMap(({ exits }) => exits)
            .map((exit) => ({ range: rangeOf(exit, source), hoverMessage: new vscode.MarkdownString(exitTooltip([exit])) }));
        const icons = [...this.#icons].map(([kind, type]): [vscode.TextEditorDecorationType, vscode.DecorationOptions[]] => [
            type,
            markers.filter(({ primary }) => primary.kind === kind).map(({ primary }) => ({ range: rangeOf(primary, source) })),
        ]);
        return new Map([[this.#hovers, hovers], ...icons]);
    }

    /** Replaces the decorations of `editor`. */
    #decorate(editor: vscode.TextEditor, decorations: Decorations): void {
        const previous = this.#used.get(editor) ?? new Set();
        const used = new Set<vscode.TextEditorDecorationType>();
        for (const type of [this.#hovers, ...this.#icons.values()]) {
            const options = decorations.get(type) ?? [];
            if (options.length > 0) {
                used.add(type);
            }
            if (options.length > 0 || previous.has(type)) {
                editor.setDecorations(type, options);
            }
        }
        this.#used.set(editor, used);
    }
}

function createIcon(kind: ExitPointKind, extensionUri: vscode.Uri): vscode.TextEditorDecorationType {
    const appearance = (theme: 'light' | 'dark'): vscode.ThemableDecorationRenderOptions => ({
        gutterIconPath: vscode.Uri.joinPath(extensionUri, exitIconPath(kind, theme)),
        gutterIconSize: ICON_SIZE,
        overviewRulerColor: EXIT_COLORS[kind][theme] + RULER_ALPHA,
    });
    return vscode.window.createTextEditorDecorationType({
        rangeBehavior: vscode.DecorationRangeBehavior.ClosedClosed,
        overviewRulerLane: vscode.OverviewRulerLane.Center,
        light: appearance('light'),
        dark: appearance('dark'),
    });
}

function rangeOf(exit: ExitPoint, source: SourceText): vscode.Range {
    const { start, end } = exitKeyword(source.text, exit);
    return new vscode.Range(source.lineAt(start), source.columnAt(start), source.lineAt(end), source.columnAt(end));
}
