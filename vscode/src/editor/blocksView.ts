import * as vscode from 'vscode';
import { KIND_LABELS, lineCountOf, type SemanticBlock } from '../core/blocks/models.ts';
import { indentationOf } from '../core/text.ts';
import { codeSpan } from '../core/ui/markdown.ts';
import type { Services } from '../services.ts';
import { isFormerText } from './comparison.ts';
import { contextValueFor, detailFor, iconFor, isInitiallyExpanded, labelFor } from './editing/blockPresentation.ts';
import { type BlockReference, blockTarget, nodeAtCursor, parseReference } from './editing/blockTarget.ts';
import { lineAfterMove, MOVE_OBSTACLES, planDrop, planDropAtEnd } from './editing/movement.ts';
import { moveBlock } from './editing/moveBlock.ts';
import { buildOutline, nodeCovering, type OutlineNode } from './editing/outline.ts';
import { NotApplicable, reportProblems } from './editing/problems.ts';
import { uncoverLine } from './editing/textChanges.ts';

const VIEW_ID = 'semanticUnderstanding.blocks';

/** Not contributed to the command palette because it needs an argument. */
const REVEAL_COMMAND = '_semanticUnderstanding.revealBlock';

/** Type of dragged items; VS Code requires the identifier of the view in lower case. */
const DRAG_TYPE = `application/vnd.code.tree.${VIEW_ID.toLowerCase()}`;

/** Scheme of the made-up resources through which items of outdated blocks get their color and marker. */
const STALE_SCHEME = 'semantic-understanding-stale';

const FOLLOW_DELAY_MS = 100;

/** Registers the "Semantic Blocks" view: an outline of the active editor in which blocks are reordered by dragging. */
export function registerBlocksView(services: Services): vscode.Disposable {
    return new BlocksView(services);
}

/** An item of the view. Passed to the commands in its menu, which expect a `BlockReference`. */
interface BlockElement extends BlockReference {
    readonly node: OutlineNode;
    readonly parent: BlockElement | undefined;
    readonly children: readonly BlockElement[];
}

class BlocksView
    implements
        vscode.TreeDataProvider<BlockElement>,
        vscode.TreeDragAndDropController<BlockElement>,
        vscode.FileDecorationProvider,
        vscode.Disposable
{
    readonly onDidChangeTreeData: vscode.Event<undefined>;
    readonly dropMimeTypes = [DRAG_TYPE];
    readonly dragMimeTypes = [DRAG_TYPE];
    readonly #services: Services;
    readonly #changes = new vscode.EventEmitter<undefined>();
    readonly #view: vscode.TreeView<BlockElement>;
    readonly #subscriptions: vscode.Disposable;
    /** Editor whose blocks are shown. */
    #editor: vscode.TextEditor | undefined;
    #outline: readonly OutlineNode[] = [];
    #elements: readonly BlockElement[] = [];
    #followTimer: NodeJS.Timeout | undefined;

    constructor(services: Services) {
        this.#services = services;
        this.onDidChangeTreeData = this.#changes.event;
        this.#view = vscode.window.createTreeView(VIEW_ID, { treeDataProvider: this, dragAndDropController: this });
        this.#subscriptions = vscode.Disposable.from(
            this.#view,
            this.#changes,
            vscode.window.registerFileDecorationProvider(this),
            vscode.commands.registerCommand(REVEAL_COMMAND, (element: unknown) => reportProblems(services, () => this.#open(element))),
            services.analysis.onDidChange((document) => {
                if (document === this.#editor?.document) {
                    this.#refresh();
                }
            }),
            vscode.window.onDidChangeActiveTextEditor(() => this.#onEditorsChanged()),
            vscode.window.onDidChangeVisibleTextEditors(() => this.#onEditorsChanged()),
            vscode.window.onDidChangeTextEditorSelection(({ textEditor }) => {
                if (textEditor === this.#editor) {
                    this.#followSoon();
                }
            }),
            this.#view.onDidChangeVisibility(() => this.#followSoon()),
        );
        this.#onEditorsChanged();
    }

    dispose(): void {
        clearTimeout(this.#followTimer);
        this.#subscriptions.dispose();
    }

    getChildren(element?: BlockElement): BlockElement[] {
        return [...(element?.children ?? this.#elements)];
    }

    getParent(element: BlockElement): BlockElement | undefined {
        return element.parent;
    }

    getTreeItem(element: BlockElement): vscode.TreeItem {
        const { node } = element;
        const { block } = node;
        const { icon, color } = iconFor(block.kind);
        const item = new vscode.TreeItem(labelFor(block), collapsibleState(node));
        item.id = `${element.uri.toString()}${node.id}`;
        item.description = detailFor(block);
        item.iconPath = new vscode.ThemeIcon(icon, new vscode.ThemeColor(color));
        item.tooltip = tooltipFor(block);
        item.contextValue = contextValueFor(block);
        item.command = { command: REVEAL_COMMAND, title: 'Show Block', arguments: [element] };
        const isStale = block.freshness === 'STALE';
        if (isStale) {
            item.resourceUri = vscode.Uri.from({ scheme: STALE_SCHEME, path: `/${encodeURIComponent(node.id)}` });
        }
        const label = `${labelFor(block)}, ${KIND_LABELS[block.kind]}, ${lineCountOf(block)} lines`;
        item.accessibilityInformation = { label: isStale ? `${label}, description may be outdated` : label };
        return item;
    }

    provideFileDecoration(uri: vscode.Uri): vscode.FileDecoration | undefined {
        return uri.scheme === STALE_SCHEME
            ? new vscode.FileDecoration('●', 'The description may be outdated', new vscode.ThemeColor('list.warningForeground'))
            : undefined;
    }

    handleDrag([element]: readonly BlockElement[], dataTransfer: vscode.DataTransfer): void {
        if (element !== undefined) {
            const { uri, startLine, endLine } = element;
            dataTransfer.set(DRAG_TYPE, new vscode.DataTransferItem(JSON.stringify({ uri: uri.toString(), startLine, endLine })));
        }
    }

    async handleDrop(target: BlockElement | undefined, dataTransfer: vscode.DataTransfer): Promise<void> {
        const dragged = dataTransfer.get(DRAG_TYPE);
        if (dragged !== undefined) {
            await reportProblems(this.#services, async () => this.#move(parseReference(JSON.parse(await dragged.asString())), target));
        }
    }

    /** Moves the block `dragged` to `target` or, if it was dropped below all items, to the end of its scope. */
    async #move(dragged: BlockReference | undefined, target: BlockElement | undefined): Promise<void> {
        if (dragged === undefined) {
            return;
        }
        const context = await blockTarget(this.#services, dragged);
        const { editor, analysis, outline, node } = context;
        const source = { lines: analysis.source.lines, language: analysis.language, outline };
        const targetNode = target && nodeCovering(outline, { start: target.startLine, end: target.endLine });
        if (target !== undefined && (targetNode === undefined || target.uri.toString() !== editor.document.uri.toString())) {
            throw new NotApplicable('The blocks have changed in the meantime. Please try again.');
        }
        const plan = targetNode === undefined ? planDropAtEnd(source, node) : planDrop(source, node, targetNode);
        if (typeof plan === 'string') {
            throw new NotApplicable(MOVE_OBSTACLES[plan]);
        }
        if (plan !== undefined) {
            await moveBlock(this.#services, context, plan);
            const moved = { start: lineAfterMove(plan, node.block.startLine), end: lineAfterMove(plan, node.block.endLine) };
            editor.revealRange(rangeInEditor(moved.start, moved.end), vscode.TextEditorRevealType.InCenterIfOutsideViewport);
            await this.#select(nodeCovering(this.#outline, moved));
        }
    }

    /** Shows the block of a clicked item in its editor. The focus stays in the view for navigating with the keyboard. */
    async #open(element: unknown): Promise<void> {
        const { editor, analysis, node } = await blockTarget(this.#services, parseReference(element));
        const { startLine, endLine } = node.block;
        const shown = await vscode.window.showTextDocument(editor.document, {
            preserveFocus: true,
            ...(editor.viewColumn !== undefined && { viewColumn: editor.viewColumn }),
        });
        // The block may be hidden in the card of another one, but its own card is just what the user wants to see
        const own = this.#services.cards.isCollapsed(shown, node.block);
        if (!own) {
            await uncoverLine(this.#services.cards, shown, startLine);
        }
        const start = new vscode.Position(startLine, indentationOf(analysis.source.line(startLine)).length);
        shown.selection = new vscode.Selection(start, start);
        shown.revealRange(rangeInEditor(startLine, endLine), vscode.TextEditorRevealType.InCenterIfOutsideViewport);
    }

    #onEditorsChanged(): void {
        const { activeTextEditor, visibleTextEditors } = vscode.window;
        const isStillShown = this.#editor !== undefined && visibleTextEditors.includes(this.#editor);
        // While a webview such as the comment pane has the focus, there is no active text editor. The left side of a comparison
        // belongs to the file on the right.
        const isWorkedOn = activeTextEditor !== undefined && !isFormerText(activeTextEditor.document);
        const editor = isWorkedOn ? activeTextEditor : isStillShown ? this.#editor : undefined;
        const isSameFile = editor?.document === this.#editor?.document;
        this.#editor = editor;
        if (!isSameFile || editor === undefined) {
            this.#refresh();
        }
    }

    #refresh(): void {
        const document = this.#editor?.document;
        const analysis = document && this.#services.analysis.peek(document);
        this.#outline = buildOutline(analysis?.blocks ?? []);
        this.#elements = document === undefined ? [] : this.#outline.map((node) => elementFor(document.uri, node, undefined));
        this.#view.message = analysis !== undefined && this.#outline.length === 0 ? 'There are no semantic blocks in this file.' : undefined;
        this.#changes.fire(undefined);
        this.#followSoon();
    }

    #followSoon(): void {
        clearTimeout(this.#followTimer);
        this.#followTimer = setTimeout(() => void this.#followCursor(), FOLLOW_DELAY_MS);
    }

    /** Selects the item of the innermost block at the cursor. */
    async #followCursor(): Promise<void> {
        if (this.#editor === undefined) {
            return;
        }
        const [selected] = this.#view.selection;
        const isAtSelected = selected?.startLine === this.#editor.selection.active.line && selected.uri.toString() === this.#editor.document.uri.toString();
        // Of several blocks starting on the same line, the user may have clicked an outer one
        if (!isAtSelected) {
            await this.#select(nodeAtCursor(this.#services, { editor: this.#editor, outline: this.#outline }));
        }
    }

    async #select(node: OutlineNode | undefined): Promise<void> {
        const element = node && findElement(this.#elements, node);
        // Revealing an item would open the view if it was hidden
        if (element !== undefined && this.#view.visible) {
            try {
                await this.#view.reveal(element, { select: true, focus: false, expand: false });
            } catch (error) {
                this.#services.log.debug('The item of a block could not be selected.', error);
            }
        }
    }
}

function elementFor(uri: vscode.Uri, node: OutlineNode, parent: BlockElement | undefined): BlockElement {
    const children: BlockElement[] = [];
    const { startLine, endLine } = node.block;
    const element = { uri, startLine, endLine, node, parent, children };
    children.push(...node.children.map((child) => elementFor(uri, child, element)));
    return element;
}

function findElement(elements: readonly BlockElement[], node: OutlineNode): BlockElement | undefined {
    const path: OutlineNode[] = [];
    for (let current: OutlineNode | undefined = node; current !== undefined; current = current.parent) {
        path.unshift(current);
    }
    let found: BlockElement | undefined;
    for (const step of path) {
        found = (found?.children ?? elements).find((element) => element.node === step);
    }
    return found;
}

function collapsibleState(node: OutlineNode): vscode.TreeItemCollapsibleState {
    if (node.children.length === 0) {
        return vscode.TreeItemCollapsibleState.None;
    }
    return isInitiallyExpanded(node) ? vscode.TreeItemCollapsibleState.Expanded : vscode.TreeItemCollapsibleState.Collapsed;
}

function rangeInEditor(startLine: number, endLine: number): vscode.Range {
    return new vscode.Range(startLine, 0, endLine, Number.MAX_SAFE_INTEGER);
}

/** The complete description together with what identifies the block. */
function tooltipFor(block: SemanticBlock): vscode.MarkdownString {
    const tooltip = new vscode.MarkdownString('', true);
    tooltip.appendMarkdown('**').appendText(block.summary).appendMarkdown('**');
    if (block.description !== '') {
        tooltip.appendMarkdown('\n\n').appendText(block.description);
    }
    if (block.header !== undefined) {
        tooltip.appendMarkdown(`\n\n${codeSpan(block.header)}`);
    }
    if (block.externalDescriptionSource !== undefined) {
        tooltip.appendMarkdown('\n\nDescription from ').appendText(block.externalDescriptionSource);
    }
    if (block.freshness === 'STALE') {
        tooltip.appendMarkdown('\n\n$(warning) The code has changed since it was described. The description may be outdated.');
    }
    tooltip.appendMarkdown(`\n\n${KIND_LABELS[block.kind]} · lines ${block.startLine + 1}–${block.endLine + 1}`);
    return tooltip;
}
