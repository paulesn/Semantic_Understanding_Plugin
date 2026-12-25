import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import { openAnalyzed, parkPointer, services, shootDetail, shootThemes, untilEqual, withWorkbench } from './aidsSupport.ts';
import { delay, test, until, type Workbench } from './harness.ts';

const RUST = 'cards.rs';

interface DisplayedItem {
    readonly name: string;
    readonly text: string;
    readonly icon: string;
    readonly label: string;
    readonly x: number;
    readonly y: number;
}

/** Items of this extension in the status bar, from left to right. */
async function displayedItems(workbench: Workbench): Promise<DisplayedItem[]> {
    return workbench.evaluate(`[...document.querySelectorAll('.statusbar-item[id^="semanticunderstanding."]')]
        .filter((item) => item.getBoundingClientRect().width > 0)
        .map((item) => {
            const { x, y, width, height } = item.getBoundingClientRect();
            const link = item.querySelector('a');
            const icon = [...item.querySelector('.codicon').classList].find((name) => name.startsWith('codicon-')).slice(8);
            return { name: item.id.split('.').at(-1), text: item.textContent.trim(), icon, label: link.getAttribute('aria-label') ?? item.getAttribute('aria-label'), x: x + width / 2, y: y + height / 2 };
        })
        .sort((a, b) => a.x - b.x)`);
}

/** Names of the modes that are displayed as switched on. */
async function activeModes(workbench: Workbench): Promise<string[]> {
    return (await displayedItems(workbench)).filter(({ icon }) => icon === 'circle-filled').map(({ text }) => text);
}

async function click(workbench: Workbench, text: string): Promise<void> {
    const item = (await displayedItems(workbench)).find((candidate) => candidate.text === text || candidate.name === text);
    assert.ok(item, `there must be an item ${text}`);
    await workbench.click(item.x, item.y);
    await parkPointer(workbench);
}

test('statusBar: offers actions and modes for supported editors', async () => {
    await openAnalyzed(RUST);
    await withWorkbench(async (workbench) => {
        await parkPointer(workbench);
        await untilEqual(async () => (await displayedItems(workbench)).length, 5, 'all items');
        const items = await displayedItems(workbench);
        assert.deepEqual(
            items.map(({ name, icon, text }) => `${name} ${icon} ${text}`.trim()),
            [
                ...['collapseAll collapse-all', 'expandAll expand-all'],
                ...['comments circle-outline Comments', 'exitPoints circle-filled Exits', 'fade circle-outline Fade'],
            ],
        );
        const labels = items.map(({ label }) => label);
        assert.deepEqual(labels, ['Collapse all semantic blocks into cards', 'Expand all cards', 'Split Comments, off', 'Exit-Point Markers, on', 'Fade Unrelated Code, off']);

        await vscode.window.showTextDocument(await vscode.workspace.openTextDocument({ language: 'plaintext', content: 'text' }));
        await untilEqual(async () => (await displayedItems(workbench)).length, 0, 'no items for plain text');
        const document = vscode.window.activeTextEditor?.document;
        assert.ok(document);
        await vscode.languages.setTextDocumentLanguage(document, 'python');
        await untilEqual(async () => (await displayedItems(workbench)).length, 5, 'the items after the language was changed');
        await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
        await untilEqual(async () => (await displayedItems(workbench)).length, 5, 'the items of the first editor');
        await vscode.commands.executeCommand('workbench.action.closeAllEditors');
        await untilEqual(async () => (await displayedItems(workbench)).length, 0, 'no items without an editor');
    });
});

test('statusBar: clicking the items works', async () => {
    const editor = await openAnalyzed(RUST);
    const { cards } = await services();
    await withWorkbench(async (workbench) => {
        await untilEqual(() => activeModes(workbench), ['Exits'], 'the default modes');
        await click(workbench, 'collapseAll');
        await until(() => cards.collapsedBlocks(editor).length > 0, 'cards');
        await click(workbench, 'expandAll');
        await until(() => cards.collapsedBlocks(editor).length === 0, 'no cards');

        await click(workbench, 'Fade');
        await untilEqual(() => activeModes(workbench), ['Exits', 'Fade'], 'fading to be on');
        await click(workbench, 'Exits');
        await untilEqual(() => activeModes(workbench), ['Fade'], 'exit points to be off');
        await click(workbench, 'Exits');
        await click(workbench, 'Comments');
        await untilEqual(() => activeModes(workbench), ['Comments', 'Exits', 'Fade'], 'all modes to be on');
        await delay(500);
        await shootThemes(workbench, 'status-bar');
        await shootDetail(workbench, 'status-bar-detail', { x: 640, y: 768, width: 640, height: 32 }, 2);

        const fade = (await displayedItems(workbench)).find(({ text }) => text === 'Fade');
        assert.ok(fade);
        await workbench.hover(fade.x, fade.y);
        await delay(1200);
        await workbench.screenshot('status-bar-tooltip');
        await parkPointer(workbench);

        await click(workbench, 'Comments');
        await untilEqual(() => activeModes(workbench), ['Exits', 'Fade'], 'the comments to be off');
        await click(workbench, 'Fade');
        await untilEqual(() => activeModes(workbench), ['Exits'], 'fading to be off');
    });
    for (const mode of ['fade.enabled', 'exitPoints.enabled']) {
        await vscode.workspace.getConfiguration('semanticUnderstanding').update(mode, undefined, vscode.ConfigurationTarget.Global);
    }
});

test('statusBar: the state of the comment pane belongs to the active file', async () => {
    const first = await openAnalyzed(RUST);
    const toggleComments = async (): Promise<void> => {
        await vscode.commands.executeCommand('semanticUnderstanding.toggleSplitComments');
    };
    await withWorkbench(async (workbench) => {
        const untilComments = (isOn: boolean, message: string): Promise<void> =>
            untilEqual(async () => (await activeModes(workbench)).includes('Comments'), isOn, message);
        await toggleComments();
        await untilComments(true, 'on after opening the pane');
        await vscode.window.showTextDocument(vscode.Uri.joinPath(first.document.uri, '..', 'exits.rs'), { viewColumn: vscode.ViewColumn.One, preview: false });
        await untilComments(false, 'off in a file without the pane');
        await toggleComments();
        await untilComments(true, 'on for the second file');
        await toggleComments();
        await untilComments(false, 'off again');
        await vscode.window.showTextDocument(first.document, vscode.ViewColumn.One);
        await untilComments(true, 'still on for the first file');
        const pane = vscode.window.tabGroups.all.flatMap(({ tabs }) => tabs).find(({ input }) => input instanceof vscode.TabInputWebview);
        assert.ok(pane);
        await vscode.window.tabGroups.close(pane);
        await untilComments(false, 'off after closing the pane');

        const content = 'let a = 1; // one\n';
        await vscode.window.showTextDocument(await vscode.workspace.openTextDocument({ language: 'rust', content }), vscode.ViewColumn.One);
        await toggleComments();
        await untilComments(true, 'on for an untitled file');
        await toggleComments();
        await untilComments(false, 'off for an untitled file');
    });
});

test('statusBar: offers no cards where there cannot be any', async () => {
    const editor = await openAnalyzed(RUST);
    const { cards } = await services();
    const { uri } = editor.document;
    await withWorkbench(async (workbench) => {
        const names = async (): Promise<string[]> => (await displayedItems(workbench)).map(({ name }) => name);
        const all = ['collapseAll', 'expandAll', 'comments', 'exitPoints', 'fade'];
        await untilEqual(names, all, 'all items');
        await vscode.commands.executeCommand('vscode.diff', vscode.Uri.joinPath(uri, '..', 'exits.rs'), uri, 'Comparison', { viewColumn: vscode.ViewColumn.One, preview: false });
        const diff = await until(() => {
            const { activeTextEditor } = vscode.window;
            return activeTextEditor?.viewColumn === undefined && activeTextEditor?.document === editor.document ? activeTextEditor : undefined;
        }, 'the comparison');
        await untilEqual(names, ['comments', 'exitPoints', 'fade'], 'the items that work in a comparison');

        const notifications = (): Promise<string> =>
            workbench.evaluate('[...document.querySelectorAll(".notification-toast")].map((toast) => toast.textContent).join()');
        for (const command of ['collapseAll', 'expandAll', 'toggleBlock']) {
            await vscode.commands.executeCommand(`semanticUnderstanding.${command}`);
            await until(async () => (await notifications()).includes('cannot be shown as cards in comparisons'), `an explanation why "${command}" does nothing`);
            await vscode.commands.executeCommand('notifications.clearAll');
            // VS Code hides messages that follow each other too quickly
            await delay(900);
        }
        assert.deepEqual(cards.collapsedBlocks(diff), []);

        await vscode.commands.executeCommand('workbench.action.quickOpen', '>Semantic Understanding: ');
        const offered = (): Promise<string[]> =>
            workbench.evaluate(`[...document.querySelectorAll('.quick-input-list .monaco-list-row .label-name')].map(({ textContent }) => textContent)`);
        const isOffered = async (title: string): Promise<boolean> => (await offered()).includes(`Semantic Understanding: ${title}`);
        await until(() => isOffered('Move Block Up'), 'the commands that work in a comparison');
        for (const title of ['Collapse All Blocks into Cards', 'Expand All Cards', 'Collapse or Expand Block at Cursor']) {
            assert.equal(await isOffered(title), false, title);
        }
        await vscode.commands.executeCommand('workbench.action.closeQuickOpen');
        await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
        await untilEqual(names, all, 'all items for the code');
    });
});
