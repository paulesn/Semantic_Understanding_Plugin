import assert from 'node:assert/strict';
import { test } from 'node:test';
import { type LineRange, newBlock, type SemanticBlock } from '../../../src/core/blocks/models.ts';
import type { LineChange } from '../../../src/editor/cards/trackedLines.ts';
import { BlockTracker, CodeAnchor } from '../../../src/settings/codeTracker.ts';
import { linesOf } from '../textSupport.ts';

/** Code that is edited while it is followed. */
class Edited {
    lines: readonly string[];
    readonly #follower: { onEdited(changes: readonly LineChange[]): void };

    constructor(lines: readonly string[], follower: { onEdited(changes: readonly LineChange[]): void }) {
        this.lines = lines;
        this.#follower = follower;
    }

    /** Replaces whole lines, beginning with `start` and ending before `end`. */
    replace(start: number, end: number, text: string): void {
        this.lines = [...this.lines.slice(0, start), ...(text === '' ? [] : text.split('\n')), ...this.lines.slice(end)];
        const change = { range: { start: { line: start, character: 0 }, end: { line: end, character: 0 } }, text: text === '' ? '' : `${text}\n` };
        this.#follower.onEdited([change]);
    }
}

const CODE = linesOf(`
    fn first() {
        one();
        two();
    }

    fn second() {
        three();
        four();
    }
`);

function anchored(lines: LineRange): { readonly code: Edited; readonly find: () => string | undefined } {
    const anchor = new CodeAnchor(CODE, lines);
    const code = new Edited(CODE, anchor);
    const find = (): string | undefined => {
        const found = anchor.locate(code.lines);
        return found && `${found.start}-${found.end}`;
    };
    return { code, find };
}

test('code anchor: follows changes above, inside, and below', () => {
    const { code, find } = anchored({ start: 1, end: 2 });
    code.replace(0, 0, '// new\n// lines');
    assert.equal(find(), '3-4');
    code.replace(4, 4, '    between();');
    assert.equal(find(), '3-5');
    code.replace(6, 6, '    below();');
    assert.equal(find(), '3-5');
});

test('code anchor: notices when the code is gone', () => {
    const deleted = anchored({ start: 1, end: 2 });
    deleted.code.replace(1, 3, '');
    assert.equal(deleted.find(), undefined);

    const rewritten = anchored({ start: 1, end: 2 });
    rewritten.code.replace(1, 3, '    something();\n    else();');
    assert.equal(rewritten.find(), undefined);

    const adjusted = anchored({ start: 1, end: 2 });
    adjusted.code.replace(2, 3, '    two(true);');
    assert.equal(adjusted.find(), '1-2');
});

test('code anchor: finds code that was cut and pasted unless it is ambiguous', () => {
    const { code, find } = anchored({ start: 5, end: 8 });
    code.replace(5, 9, '');
    code.replace(0, 0, CODE.slice(5, 9).map((line) => `  ${line}`).join('\n'));
    assert.equal(find(), '0-3');
    code.replace(4, 4, CODE.slice(5, 9).join('\n'));
    assert.equal(find(), undefined);
});

function blockOf(startLine: number, endLine: number, summary: string, fields: Partial<SemanticBlock> = {}): SemanticBlock {
    return newBlock({ startLine, endLine, summary, kind: 'FUNCTION', hasExplicitDescription: false, symbolName: summary, ...fields });
}

test('block tracker: finds the block in a later analysis', () => {
    const first = blockOf(0, 3, 'first');
    const second = blockOf(5, 8, 'second');
    const tracker = new BlockTracker({ blocks: [first, second], source: { lines: CODE } }, second);
    const code = new Edited(CODE, tracker);
    code.replace(0, 0, '// new');
    const moved = blockOf(6, 9, 'second');
    assert.deepEqual(tracker.locate({ blocks: [blockOf(1, 4, 'first'), moved], source: code }), { block: moved, live: { start: 6, end: 9 } });

    // The user added a description
    code.replace(6, 6, '/// Mine');
    const described = blockOf(6, 10, 'Mine', { symbolName: 'second', hasExplicitDescription: true });
    assert.equal(tracker.locate({ blocks: [blockOf(1, 4, 'first'), described], source: code })?.block, described);
});

test('block tracker: does not mistake another block for a deleted one', () => {
    const first = blockOf(0, 3, 'first');
    const second = blockOf(5, 8, 'second');
    const tracker = new BlockTracker({ blocks: [first, second], source: { lines: CODE } }, first);
    const code = new Edited(CODE, tracker);
    code.replace(0, 5, '');
    assert.equal(tracker.locate({ blocks: [blockOf(0, 3, 'second')], source: code }), undefined);

    const replaced = new BlockTracker({ blocks: [first, second], source: { lines: CODE } }, first);
    const other = new Edited(CODE, replaced);
    other.replace(0, 4, 'fn third() {\n    five();\n    six();\n}');
    assert.equal(replaced.locate({ blocks: [blockOf(0, 3, 'third'), second], source: other }), undefined);
});

test('block tracker: relies on the code while it cannot be parsed', () => {
    const attributed = ['#[inline]', ...CODE.slice(0, 4)];
    const block = blockOf(0, 4, 'first');
    const tracker = new BlockTracker({ blocks: [block], source: { lines: attributed } }, block);
    const code = new Edited(attributed, tracker);
    code.replace(3, 3, '    if (');
    code.replace(0, 0, '');
    code.replace(0, 0, '// above');
    assert.deepEqual(tracker.locate({ blocks: [], source: code }), { block, live: { start: 1, end: 6 } });
});
