import * as vscode from 'vscode';
import { createAnalysisService } from './editor/analysis.ts';
import { registerBlockEditing } from './editor/blockEditing.ts';
import { registerBlocksView } from './editor/blocksView.ts';
import { createCardService } from './editor/cards/cardService.ts';
import { isFormerText, registerComparison } from './editor/comparison.ts';
import { registerExitMarkers } from './editor/exitMarkers.ts';
import { registerFade } from './editor/fade.ts';
import { registerStatusBar } from './editor/statusBar.ts';
import type { Services } from './services.ts';
import { registerAiCommands } from './settings/aiCommands.ts';
import { createLlmService } from './settings/llmService.ts';
import { registerSplitComments } from './split/splitComments.ts';

/** Context key gating menus and keybindings to editors of supported languages. */
const SUPPORTED_EDITOR_CONTEXT = 'semanticUnderstanding.supportedEditor';

/** Context key showing the block view, which stays while the comment pane or another webview beside the code has the focus. */
const BLOCKS_AVAILABLE_CONTEXT = 'semanticUnderstanding.blocksAvailable';

/** Starts all features. The returned services are only exposed to integration tests. */
export function activate(context: vscode.ExtensionContext): Services | undefined {
    const log = vscode.window.createOutputChannel('Semantic Understanding', { log: true });
    const analysis = createAnalysisService(context, log);
    const llm = createLlmService(context, log);
    const cards = createCardService(context, log, analysis, llm);
    const services: Services = { context, log, analysis, cards, llm };

    context.subscriptions.push(
        log,
        analysis,
        llm,
        cards,
        registerBlockEditing(services),
        registerBlocksView(services),
        registerComparison(services),
        registerAiCommands(services),
        registerSplitComments(services),
        registerExitMarkers(services),
        registerFade(services),
        registerStatusBar(services),
        trackSupportedEditor(analysis),
    );
    return context.extensionMode === vscode.ExtensionMode.Test ? services : undefined;
}

function trackSupportedEditor(analysis: Services['analysis']): vscode.Disposable {
    let current: vscode.TextEditor | undefined;
    const update = (): void => {
        const { activeTextEditor, visibleTextEditors } = vscode.window;
        // The left side of a comparison belongs to the file on the right
        const isWorkedOn = activeTextEditor !== undefined && !isFormerText(activeTextEditor.document);
        current = isWorkedOn ? activeTextEditor : visibleTextEditors.find((editor) => editor === current);
        const setContext = (key: string, editor: vscode.TextEditor | undefined): void => {
            void vscode.commands.executeCommand('setContext', key, editor !== undefined && analysis.isSupported(editor.document));
        };
        setContext(SUPPORTED_EDITOR_CONTEXT, activeTextEditor);
        setContext(BLOCKS_AVAILABLE_CONTEXT, current);
    };
    update();
    return vscode.Disposable.from(
        vscode.window.onDidChangeActiveTextEditor(update),
        vscode.window.onDidChangeVisibleTextEditors(update),
        // The language can change without the editor changing, e.g. through "Change Language Mode".
        vscode.workspace.onDidOpenTextDocument((document) => {
            if (document === current?.document) {
                update();
            }
        }),
    );
}
