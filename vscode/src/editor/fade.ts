import * as vscode from 'vscode';
import { containsLine, type LineRange, type SemanticBlock } from '../core/blocks/models.ts';
import { FadeSource } from '../core/fade/fadeRanges.ts';
import type { OffsetRange } from '../core/lang/languageSupport.ts';
import type { SourceText } from '../core/source.ts';
import type { DocumentAnalysis, Services } from '../services.ts';
import { affectsSettings, readSettings, type Settings } from '../settings/config.ts';
import { BLOCK_DOCUMENTS } from './cards/foldingProvider.ts';
import { type LanguageServer, OccurrenceFinder } from './fade/occurrenceFinder.ts';
import { dimmedLines, findRelatedLines, type Focus, hasRelatedLine, isSameTarget } from './fade/relatedLines.ts';
import { toggleSetting } from './toggleSetting.ts';

const CURSOR_DELAY_MS = 150;

/**
 * VS Code tells which text is under the mouse pointer, but not when the pointer leaves it for the margin or another view.
 * So the focus returns to the cursor after a while, unless the reader keeps moving the pointer or scrolling.
 */
const HOVER_LIFETIME_MS = 5000;

/** Registers the mode dimming code unrelated to what the reader looks at, and the command switching it on and off. */
export function registerFade(services: Services): vscode.Disposable {
    let mode: FadeMode | undefined;
    const applySettings = (): void => {
        const settings = readSettings().fade;
        mode?.dispose();
        mode = settings.enabled ? new FadeMode(services, settings) : undefined;
    };
    applySettings();
    return vscode.Disposable.from(
        vscode.commands.registerCommand('semanticUnderstanding.toggleFade', () => toggleSetting('fade.enabled')),
        vscode.workspace.onDidChangeConfiguration((event) => {
            if (affectsSettings(event, 'fade')) {
                applySettings();
            }
        }),
        { dispose: () => mode?.dispose() },
    );
}

/**
 * Dims code in the active editor for as long as the mode is on.
 *
 * The symbol, block, or card under the mouse pointer has the focus if there is one, or else the one at the cursor.
 * Everything unrelated to it is dimmed; without a focus, nothing is.
 */
class FadeMode implements vscode.Disposable {
    readonly #services: Services;
    readonly #dimming: vscode.TextEditorDecorationType;
    readonly #finder = new OccurrenceFinder();
    readonly #subscriptions: vscode.Disposable;
    /** The cursor moves far more often than the text changes. */
    readonly #files = new WeakMap<SourceText, FadeSource>();
    #editor: vscode.TextEditor | undefined;
    /** Last known position of the mouse pointer, until it can be assumed that the reader uses the cursor instead. */
    #pointer: vscode.Position | undefined;
    #pointerTimer: NodeJS.Timeout | undefined;
    #refreshTimer: NodeJS.Timeout | undefined;
    /** Incremented to drop the results of a search in progress. */
    #generation = 0;
    /** What is shown in `#editor`. */
    #shown: { readonly version: number; readonly related: ReadonlySet<number> } | undefined;

    constructor(services: Services, { opacity, onHover }: Settings['fade']) {
        this.#services = services;
        this.#dimming = vscode.window.createTextEditorDecorationType({ opacity: String(opacity / 100) });
        const follow = (): void => this.#follow();
        this.#subscriptions = vscode.Disposable.from(
            this.#dimming,
            vscode.window.onDidChangeActiveTextEditor(follow),
            vscode.window.onDidChangeVisibleTextEditors(follow),
            // Also sent when a document gets another language
            vscode.workspace.onDidOpenTextDocument(follow),
            vscode.window.onDidChangeTextEditorSelection(({ textEditor }) => this.#onCursorMoved(textEditor)),
            vscode.window.onDidChangeTextEditorVisibleRanges(({ textEditor }) => this.#onScrolled(textEditor)),
            vscode.workspace.onDidChangeTextDocument((event) => this.#onEdited(event)),
            services.analysis.onDidChange((document) => this.#onAnalyzed(document)),
            services.cards.onDidChange((editor) => this.#onCardsChanged(editor)),
            onHover
                ? vscode.languages.registerHoverProvider(BLOCK_DOCUMENTS, {
                      // Contributes nothing to the hover, only learns about the pointer
                      provideHover: (document, position) => this.#onPointed(document, position),
                  })
                : { dispose: () => undefined },
        );
        this.#follow();
    }

    dispose(): void {
        this.#leave();
        this.#subscriptions.dispose();
    }

    /** Moves on to the active editor. */
    #follow(): void {
        const { activeTextEditor: active, visibleTextEditors } = vscode.window;
        const current = this.#editor;
        // The comment pane and panels like the output can be active, but the reader still sees the code next to them
        const isBesideCode = active?.viewColumn === undefined && current !== undefined && visibleTextEditors.includes(current);
        const next = isBesideCode ? current : active;
        // Dimming a diff, which has no column, would hide changes
        const editor = next?.viewColumn !== undefined && this.#services.analysis.isSupported(next.document) ? next : undefined;
        if (editor !== current) {
            this.#leave();
            this.#editor = editor;
            void this.#refresh();
        }
    }

    #leave(): void {
        this.#generation++;
        this.#forgetPointer();
        clearTimeout(this.#refreshTimer);
        const editor = this.#editor;
        if (editor !== undefined && vscode.window.visibleTextEditors.includes(editor)) {
            editor.setDecorations(this.#dimming, []);
        }
        if (editor !== undefined) {
            this.#services.cards.setDimmed(editor, undefined);
        }
        this.#shown = undefined;
        this.#editor = undefined;
    }

    #onCursorMoved(editor: vscode.TextEditor): void {
        if (editor === this.#editor) {
            // A pointer resting somewhere in the text must not keep the focus
            this.#forgetPointer();
            this.#refreshLater();
        }
    }

    #onScrolled(editor: vscode.TextEditor): void {
        if (editor === this.#editor && this.#pointer !== undefined) {
            this.#keepPointer(this.#pointer);
        }
    }

    #onEdited({ document, contentChanges }: vscode.TextDocumentChangeEvent): void {
        if (document === this.#editor?.document && contentChanges.length > 0) {
            // Continues when the text has been analyzed
            this.#generation++;
            this.#forgetPointer();
        }
    }

    #onAnalyzed(document: vscode.TextDocument): void {
        if (document === this.#editor?.document) {
            const source = this.#services.analysis.peek(document)?.source;
            if (source === undefined || !this.#files.has(source)) {
                void this.#refresh();
            }
        }
    }

    #onCardsChanged(editor: vscode.TextEditor): void {
        if (editor === this.#editor) {
            this.#dimText();
            // Expanding a card can take away the block that has the focus
            this.#refreshLater();
        }
    }

    #onPointed(document: vscode.TextDocument, position: vscode.Position): undefined {
        const editor = this.#editor;
        const source = this.#currentAnalysis()?.source;
        if (editor === undefined || source === undefined || document !== editor.document) {
            return;
        }
        const previous = this.#pointer && this.#focusAt(editor, source, this.#pointer);
        this.#keepPointer(position);
        if (!isSameTarget(source.text, previous, this.#focusAt(editor, source, position))) {
            void this.#refresh();
        }
    }

    #keepPointer(position: vscode.Position): void {
        this.#forgetPointer();
        this.#pointer = position;
        this.#pointerTimer = setTimeout(() => {
            this.#pointer = undefined;
            void this.#refresh();
        }, HOVER_LIFETIME_MS);
    }

    #forgetPointer(): void {
        clearTimeout(this.#pointerTimer);
        this.#pointer = undefined;
    }

    #refreshLater(): void {
        clearTimeout(this.#refreshTimer);
        this.#refreshTimer = setTimeout(() => void this.#refresh(), CURSOR_DELAY_MS);
    }

    /** Finds out what is related to the focus and dims the rest. */
    async #refresh(): Promise<void> {
        clearTimeout(this.#refreshTimer);
        const generation = ++this.#generation;
        const editor = this.#editor;
        if (editor === undefined) {
            return;
        }
        if (this.#services.analysis.peek(editor.document) === undefined) {
            // The document has become too large, or it was just opened
            this.#show(editor, editor.document.version, new Set());
        }
        const analysis = this.#currentAnalysis();
        if (analysis === undefined) {
            return;
        }
        const { source, language } = analysis;
        const { document, selection } = editor;
        const fade = this.#fileOf(analysis);
        const file = { fade, source, language, server: languageServerOf(document, source) };
        const candidates = [this.#pointer, selection.active].filter((position) => position !== undefined);
        try {
            const related = await findRelatedLines(
                fade,
                candidates.map((position) => this.#focusAt(editor, source, position)),
                (identifier) => this.#finder.find(file, identifier),
            );
            if (generation === this.#generation) {
                this.#show(editor, analysis.version, related);
            }
        } catch (error) {
            this.#services.log.error(`${language.displayName}: finding related code failed.`, error);
        }
    }

    #show(editor: vscode.TextEditor, version: number, related: ReadonlySet<number>): void {
        const previous = this.#shown;
        if (previous?.version === version && isSameSet(previous.related, related)) {
            return;
        }
        const shown = { version, related };
        this.#shown = shown;
        this.#dimText();
        // Cards of a hidden editor cannot be reset. They ask again when it returns, maybe after the mode was switched off.
        const isRelated = (block: SemanticBlock): boolean => this.#shown !== shown || hasRelatedLine(block, related);
        this.#services.cards.setDimmed(editor, related.size === 0 ? undefined : isRelated);
    }

    #dimText(): void {
        const editor = this.#editor;
        const shown = this.#shown;
        if (editor === undefined || shown?.version !== editor.document.version) {
            return;
        }
        const { document } = editor;
        const lines = dimmedLines(shown.related, document.lineCount, this.#services.cards.collapsedBlocks(editor));
        editor.setDecorations(
            this.#dimming,
            lines.map(({ start, end }) => new vscode.Range(document.lineAt(start).range.start, document.lineAt(end).range.end)),
        );
    }

    /** Analysis of the current text; if it is not finished yet, `#onAnalyzed` will be called. */
    #currentAnalysis(): DocumentAnalysis | undefined {
        const document = this.#editor?.document;
        const analysis = document && this.#services.analysis.peek(document);
        return analysis?.version === document?.version ? analysis : undefined;
    }

    #fileOf({ source, blocks, language }: DocumentAnalysis): FadeSource {
        const file = this.#files.get(source) ?? new FadeSource(source, blocks, language.commentSyntax, language.id);
        this.#files.set(source, file);
        return file;
    }

    #focusAt(editor: vscode.TextEditor, source: SourceText, { line, character }: vscode.Position): Focus {
        const cards = this.#services.cards.collapsedBlocks(editor).map(({ startLine, endLine }): LineRange => ({ start: startLine, end: endLine }));
        return { offset: source.offsetAt(line, character), cardLines: cards.find((lines) => containsLine(lines, line)) };
    }
}

function isSameSet(first: ReadonlySet<number>, second: ReadonlySet<number>): boolean {
    return first.size === second.size && [...first].every((value) => second.has(value));
}

/** Asks whatever extension provides language features for `document`, whose text is `source`. */
function languageServerOf({ uri }: vscode.TextDocument, source: SourceText): LanguageServer {
    const ask = async <T>(command: string, offset: number): Promise<readonly T[]> => {
        const position = new vscode.Position(source.lineAt(offset), source.columnAt(offset));
        return (await vscode.commands.executeCommand<readonly T[] | undefined>(command, uri, position)) ?? [];
    };
    const toOffsets = ({ start, end }: vscode.Range): OffsetRange => ({
        start: source.offsetAt(start.line, start.character),
        end: source.offsetAt(end.line, end.character),
    });
    return {
        references: async (offset) => {
            const locations = await ask<vscode.Location>('vscode.executeReferenceProvider', offset);
            return locations.filter((location) => location.uri.toString() === uri.toString()).map(({ range }) => toOffsets(range));
        },
        highlights: async (offset) => {
            const highlights = await ask<vscode.DocumentHighlight>('vscode.executeDocumentHighlights', offset);
            return highlights.map(({ range, kind }) => ({ ...toOffsets(range), isText: kind === undefined || kind === vscode.DocumentHighlightKind.Text }));
        },
    };
}
