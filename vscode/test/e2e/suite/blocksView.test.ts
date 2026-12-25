import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import { assertOrder, assertUndone, blockIn, openAnalyzed, positionOf, putCursor, services, untilNotified } from './editingSupport.ts';
import { delay, report, test, until, Workbench } from './harness.ts';

const RUST = 'editing/orders.rs';
const PYTHON = 'editing/orders.py';
const TSX = 'editing/Orders.tsx';

/** What the view shows about a block. */
interface Item {
    readonly label: string;
    readonly detail: string;
    readonly level: number;
    readonly isSelected: boolean;
    readonly isStale: boolean;
    /** Center of the item in the window. */
    readonly x: number;
    readonly y: number;
}

/** Opens the view and gives access to its items through the page of the workbench. */
class View {
    readonly workbench: Workbench;

    private constructor(workbench: Workbench) {
        this.workbench = workbench;
    }

    /** Shows the view as the only expanded one in a wider side bar. */
    static async show(): Promise<View> {
        const view = new View(await Workbench.connect());
        await vscode.commands.executeCommand('semanticUnderstanding.blocks.focus');
        const others = `[...document.querySelectorAll('.sidebar .pane-header.expanded')].filter((header) => !header.textContent.includes('Semantic Blocks'))`;
        await view.workbench.evaluate(`${others}.forEach((header) => header.click())`);
        const width = () => view.workbench.evaluate<number>(`document.querySelector('.part.sidebar').getBoundingClientRect().width`);
        while ((await width()) < 340) {
            await vscode.commands.executeCommand('workbench.action.increaseViewSize');
        }
        await vscode.commands.executeCommand('workbench.action.focusActiveEditorGroup');
        // Otherwise, the tooltip of an item under the mouse may cover others
        await view.workbench.hover(900, 600);
        return view;
    }

    items(): Promise<Item[]> {
        return this.workbench.evaluate<Item[]>(`[...document.querySelectorAll('.pane')]
            .filter((pane) => pane.querySelector('.pane-header')?.textContent.includes('Semantic Blocks'))
            .flatMap((pane) => [...pane.querySelectorAll('.monaco-list-row')])
            .sort((a, b) => a.dataset.index - b.dataset.index)
            .map((row) => {
                const bounds = row.getBoundingClientRect();
                return {
                    label: row.querySelector('.label-name')?.textContent ?? '',
                    detail: row.querySelector('.label-description')?.textContent ?? '',
                    level: Number(row.getAttribute('aria-level')),
                    isSelected: row.classList.contains('selected'),
                    isStale: row.getAttribute('aria-label').includes('outdated'),
                    x: bounds.x + bounds.width / 2,
                    y: bounds.y + bounds.height / 2,
                };
            })`);
    }

    /** The items once the view has not changed for a while, i.e. updates and animations are over. */
    async settled(): Promise<Item[]> {
        let previous = '';
        let unchanged = 0;
        return until(async () => {
            const items = await this.items();
            const current = JSON.stringify(items);
            unchanged = current === previous ? unchanged + 1 : 0;
            previous = current;
            return unchanged >= 8 ? items : undefined;
        }, 'the view to settle');
    }

    async item(label: string): Promise<Item> {
        return until(async () => (await this.settled()).find((item) => item.label === label), `the item "${label}"`);
    }

    async untilSelected(label: string): Promise<void> {
        await until(async () => (await this.item(label)).isSelected, `"${label}" to be selected`);
    }

    /**
     * Drags an item to another one or, without a target, below the last one. The events are created in the page because a
     * real drag blocks a window that is not on the screen; VS Code handles them like those of the mouse.
     */
    async drag(label: string, target?: string): Promise<void> {
        const source = await this.item(label);
        const lowest = Math.max(...(await this.items()).map(({ y }) => y));
        const destination = target === undefined ? { x: source.x, y: lowest + 60 } : await this.item(target);
        await this.workbench.evaluate(`(async () => {
            const pause = () => new Promise((resolve) => setTimeout(resolve, 100));
            const dataTransfer = new DataTransfer();
            const fire = (type, x, y) => document.elementFromPoint(x, y)
                .dispatchEvent(new DragEvent(type, { dataTransfer, clientX: x, clientY: y, bubbles: true, cancelable: true }));
            const source = document.elementFromPoint(${source.x}, ${source.y});
            fire('dragstart', ${source.x}, ${source.y});
            await pause();
            for (const type of ['dragenter', 'dragover', 'dragover']) {
                fire(type, ${destination.x}, ${destination.y});
                await pause();
            }
            fire('drop', ${destination.x}, ${destination.y});
            source.dispatchEvent(new DragEvent('dragend', { dataTransfer, bubbles: true }));
        })()`);
    }

    /** Clicks a button that is shown in an item while the mouse is over it. */
    async clickAction(label: string, title: string): Promise<void> {
        const { x, y } = await this.item(label);
        await this.workbench.hover(x, y);
        const button = `[...document.querySelectorAll('.monaco-list-row .action-label')].find((action) =>
            action.getAttribute('aria-label') === '${title}' && action.getBoundingClientRect().width > 0 && Math.abs(action.getBoundingClientRect().y - ${y}) < 12)`;
        await until(() => this.workbench.evaluate<boolean>(`${button} !== undefined`), `the button "${title}"`);
        await this.workbench.evaluate(`${button}.click()`);
    }

    close(): void {
        this.workbench.close();
    }
}

/** Runs `body` with the opened view of an analyzed file. */
async function withView(file: string, body: (view: View, editor: vscode.TextEditor) => Promise<void>): Promise<void> {
    const editor = await openAnalyzed(file);
    const view = await View.show();
    try {
        await body(view, editor);
    } finally {
        view.close();
    }
}

/** Items as `label (detail)`, indented by their level. */
function format(items: readonly Item[]): string[] {
    return items.map(({ label, detail, level }) => `${'  '.repeat(level - 1)}${label} (${detail})`);
}

test('blocksView: outlines the blocks of the active editor', async () => {
    await withView(RUST, async (view) => {
        await view.item('Totals all open orders.');
        assert.deepEqual(format(await view.settled()), [
            'Totals all open orders. (FN · 15 lines)',
            '  Skip empty orders (VALIDATION · 4 lines)',
            '  Add up the prices (STEP · 5 lines)',
            'Order (TYPE · 4 lines)',
            'impl Order (IMPL · 10 lines)',
            '  is_free (FN · 3 lines)',
            '  Returns the label printed on the parcel. (FN · 4 lines)',
        ]);

        await openAnalyzed(PYTHON);
        await view.item('Total all open orders.');
        assert.deepEqual(format(await view.settled()), [
            'Total all open orders. (FN · 12 lines)',
            '  Skip empty orders (VALIDATION · 3 lines)',
            '  Add up the prices (STEP · 4 lines)',
            'Order (TYPE · 7 lines)',
            '  is_free (FN · 2 lines)',
            '  Return the label printed on the parcel. (FN · 3 lines)',
        ]);

        await openAnalyzed(TSX);
        await view.item('Lists all open orders.');
        const items = format(await view.settled());
        assert.deepEqual([items[0], items.at(-1)], ['Lists all open orders. (FN · 21 lines)', 'Row (FN · 4 lines)']);
    });
});

test('blocksView: a click shows the block, and the selection follows the cursor', async () => {
    await withView(RUST, async (view, editor) => {
        const { x, y } = await view.item('Returns the label printed on the parcel.');
        await view.workbench.click(x, y);
        const { startLine } = await blockIn(editor, 'Returns the label printed on the parcel.');
        await until(() => editor.selection.active.isEqual(new vscode.Position(startLine, 4)), 'the cursor to be at the block');

        putCursor(editor, 'let open');
        await view.untilSelected('Skip empty orders');
        putCursor(editor, 'sum += order.price');
        await view.untilSelected('for order in open');
        putCursor(editor, 'pub items');
        await view.untilSelected('Order');
    });
});

test('blocksView: dragging a block onto another one reorders them', async () => {
    await withView(RUST, async (view, editor) => {
        const original = editor.document.getText();
        await view.drag('Skip empty orders', 'Add up the prices');
        await until(() => editor.document.getText() !== original, 'the block to be moved down');
        assertOrder(editor, 'let mut sum', 'Add up the prices', 'Skip empty orders', '    sum\n');
        await view.untilSelected('Skip empty orders');
        await assertUndone(editor, original);

        const { cards } = await services();
        await cards.collapse(editor, [await blockIn(editor, 'impl Order')]);
        await view.drag('impl Order', 'Totals all open orders.');
        await until(() => editor.document.getText() !== original, 'the block to be moved up');
        assertOrder(editor, 'use std', 'impl Order', 'fn is_free', 'fn label', 'Totals all open orders', 'struct Order');
        const isCard = () => cards.collapsedBlocks(editor).map(({ summary, startLine }) => `${summary} ${startLine}`).join() === 'impl Order 2';
        await until(isCard, 'the block to be shown as a card again');
        await assertUndone(editor, original);
    });
});

test('blocksView: a block dragged into another scope is indented like its new neighbours', async () => {
    await withView(PYTHON, async (view, editor) => {
        const original = editor.document.getText();
        await view.drag('Total all open orders.', 'is_free');
        await until(() => editor.document.getText() !== original, 'the block to be moved');
        const text = editor.document.getText();
        assert.ok(text.includes('\n    def total(orders):\n        """Total all open orders."""\n        result = 0\n'), text);
        assertOrder(editor, 'class Order', 'def is_free', 'def total', 'def label');
        await assertUndone(editor, original);
    });
});

test('blocksView: dropping a block below the last item moves it to the end of its scope', async () => {
    await withView(RUST, async (view, editor) => {
        const original = editor.document.getText();
        await view.drag('Totals all open orders.');
        await until(() => editor.document.getText() !== original, 'the block to be moved');
        assertOrder(editor, 'use std', 'struct Order', 'impl Order', 'fn label', 'Totals all open orders', '    sum\n');
        assert.match(editor.document.getText(), /\}\n\n\/\/\/ Totals[^]*sum\n\}\n$/);
        await assertUndone(editor, original);
    });
});

test('blocksView: a block cannot be dragged into itself', async () => {
    await withView(RUST, async (view, editor) => {
        const original = editor.document.getText();
        await view.drag('Totals all open orders.', 'Add up the prices');
        await untilNotified('cannot be moved into itself');
        assert.equal(editor.document.getText(), original);
    });
});

test('blocksView: marks outdated descriptions and offers matching commands', async () => {
    await withView(RUST, async (view, editor) => {
        await editor.edit((edit) => edit.insert(positionOf(editor, 'order.price > 0'), 'order.is_open() && '));
        await until(async () => (await view.item('Skip empty orders')).isStale, 'the item to be marked');
        assert.equal((await view.item('is_free')).isStale, false);
        putCursor(editor, 'let open');
        await view.untilSelected('Skip empty orders');

        const { y } = await view.item('Skip empty orders');
        await view.workbench.hover(200, y);
        for (const theme of ['Dark Modern', 'Light Modern']) {
            await withTheme(`Default ${theme}`, async () => {
                await delay(800);
                report(`shot  ${await view.workbench.screenshot(`blocks-view-${theme.split(' ')[0]?.toLowerCase()}`)}`);
            });
        }

        await view.clickAction('Skip empty orders', 'Mark Block Description as Accurate');
        await until(async () => !(await view.item('Skip empty orders')).isStale, 'the mark to disappear');
        await view.clickAction('is_free', 'Edit Block Description');
        await until(() => editor.document.getText().includes('    /// \n    pub fn is_free'), 'the comment to be inserted');
        // The cursor follows a moment after the text
        await until(() => editor.selection.active.character === 8, 'the cursor to be in the comment');
    });
});

test('blocksView: says when there are no blocks', async () => {
    await withView(RUST, async (view) => {
        const document = await vscode.workspace.openTextDocument({ language: 'rust', content: 'const A: u8 = 1;\n' });
        await vscode.window.showTextDocument(document);
        const message = () => view.workbench.evaluate<string>(`document.querySelector('.sidebar .message')?.textContent ?? ''`);
        await until(async () => (await message()).includes('no semantic blocks'), 'the message');
        assert.deepEqual(await view.items(), []);
        await openAnalyzed(RUST);
        await view.item('impl Order');
        assert.equal(await message(), '');
    });
});

async function withTheme(name: string, body: () => Promise<void>): Promise<void> {
    const configuration = vscode.workspace.getConfiguration('workbench');
    await configuration.update('colorTheme', name, vscode.ConfigurationTarget.Global);
    try {
        await body();
    } finally {
        await configuration.update('colorTheme', undefined, vscode.ConfigurationTarget.Global);
    }
}

/**
 * Moves the focus to the comment pane. VS Code asks webviews every 250 ms whether they have got the focus and then makes
 * their group the active one, even if the focus is somewhere else by the time the answer arrives.
 */
async function focusPane(): Promise<void> {
    await vscode.commands.executeCommand('workbench.action.focusSecondEditorGroup');
    await until(() => vscode.window.activeTextEditor === undefined, 'the pane to have the focus');
    await delay(400);
}

test('blocksView: stays in place while the comment pane has the focus', async () => {
    await withView(RUST, async (view, editor) => {
        const { cards } = await services();
        await vscode.commands.executeCommand('semanticUnderstanding.toggleSplitComments');
        const isPane = ({ input }: vscode.Tab): boolean => input instanceof vscode.TabInputWebview;
        const pane = await until(() => vscode.window.tabGroups.all.flatMap(({ tabs }) => tabs).find(isPane), 'the comment pane');
        try {
            const sections = (): Promise<string> =>
                view.workbench.evaluate(`[...document.querySelectorAll('.sidebar .pane-header')].map(({ textContent }) => textContent).join()`);
            assert.match(await sections(), /Semantic Blocks/);
            await view.workbench.evaluate(`{
                globalThis.missingViews = 0;
                globalThis.viewObserver = new MutationObserver(() => {
                    globalThis.missingViews += document.querySelector('.sidebar').textContent.includes('Semantic Blocks') ? 0 : 1;
                });
                globalThis.viewObserver.observe(document.querySelector('.sidebar'), { childList: true, subtree: true });
            }`);
            await focusPane();
            assert.match(await sections(), /Semantic Blocks/);
            assert.equal((await view.item('Totals all open orders.')).level, 1);

            // The buttons in its title act on the file it shows
            const press = (title: string): Promise<void> =>
                view.workbench.evaluate(`[...document.querySelectorAll('.sidebar .action-label')].find((button) => button.getAttribute('aria-label')?.startsWith('${title}')).click()`);
            await press('Collapse All Blocks into Cards');
            await until(() => cards.collapsedBlocks(editor).length === 3, 'the cards');
            await focusPane();
            await press('Expand All Cards');
            await until(() => cards.collapsedBlocks(editor).length === 0, 'the cards to be expanded');

            await focusPane();
            await vscode.window.showTextDocument(editor.document, editor.viewColumn);
            await delay(400);
            assert.equal(await view.workbench.evaluate('globalThis.missingViews'), 0, 'the view must not disappear in between');

            const document = await vscode.workspace.openTextDocument({ language: 'plaintext', content: 'text' });
            await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
            await until(async () => !(await sections()).includes('Semantic Blocks'), 'the view to disappear for plain text');
        } finally {
            await view.workbench.evaluate('globalThis.viewObserver?.disconnect()');
            await vscode.window.showTextDocument(editor.document, vscode.ViewColumn.One);
            await vscode.window.tabGroups.close(pane);
            await delay(250);
        }
    });
});
