import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { type Modes, statusItems } from '../../../src/editor/status/statusItems.ts';

const OFF: Modes = { comments: false, exitPoints: false, fade: false };

function item(id: string, modes: Partial<Modes> = {}): ReturnType<typeof statusItems>[number] {
    const found = statusItems({ ...OFF, ...modes }).find((candidate) => candidate.id === id);
    assert.ok(found, id);
    return found;
}

test('statusItems: actions come before modes', () => {
    assert.deepEqual(statusItems(OFF).map(({ id }) => id), ['collapseAll', 'expandAll', 'comments', 'exitPoints', 'fade']);
});

test('statusItems: every item runs a command of the extension', () => {
    const manifest = JSON.parse(readFileSync(join(import.meta.dirname, '..', '..', '..', 'package.json'), 'utf8')) as {
        contributes: { commands: { command: string }[] };
    };
    const commands = manifest.contributes.commands.map(({ command }) => command);
    for (const { command } of statusItems(OFF)) {
        assert.ok(commands.includes(command), command);
    }
});

test('statusItems: modes show their state in icon, tooltip, and label', () => {
    for (const id of ['comments', 'exitPoints', 'fade'] as const) {
        const [on, off] = [item(id, { [id]: true }), item(id)];
        assert.match(on.text, /^\$\(circle-filled\) \w+$/);
        assert.match(off.text, /^\$\(circle-outline\) \w+$/);
        assert.match(on.tooltip, /: on\*\*\n[^]*switch off\.$/);
        assert.match(off.tooltip, /: off\*\*\n[^]*switch on\.$/);
        assert.match(on.label, /, on$/);
        assert.match(off.label, /, off$/);
    }
    assert.match(item('fade', { exitPoints: true }).label, /, off$/, 'modes are independent');
});

test('statusItems: labels are free of icons', () => {
    for (const { label, name } of statusItems(OFF)) {
        assert.doesNotMatch(label + name, /\$\(/);
    }
});
