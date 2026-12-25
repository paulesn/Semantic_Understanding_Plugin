import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { compareExitPoints, exitIconPath, exitTooltip, groupExitPoints } from '../../../src/core/exits/grouping.ts';
import { EXIT_KIND_ORDER, EXIT_KINDS, exitLabel, type ExitPoint, type ExitPointKind } from '../../../src/core/exits/models.ts';

const EXTENSION_ROOT = join(import.meta.dirname, '..', '..', '..');

function exit(line: number, offset: number, kind: ExitPointKind, label: string = kind): ExitPoint {
    return { line, offset, kind, label };
}

function primary(...kinds: readonly ExitPointKind[]): ExitPointKind | undefined {
    return groupExitPoints(kinds.map((kind, index) => exit(0, index * 10, kind)), true)[0]?.primary.kind;
}

test('exits: groups exits by line in document order', () => {
    const markers = groupExitPoints([exit(7, 90, 'BREAK'), exit(2, 25, 'PROPAGATE'), exit(2, 20, 'PROPAGATE')], true);
    assert.deepEqual(markers.map((marker) => marker.line), [2, 7]);
    assert.deepEqual(markers[0]?.exits.map(({ offset }) => offset), [20, 25]);
});

test('exits: the most severe exit determines the icon regardless of its position', () => {
    assert.equal(primary('AWAIT', 'RETURN'), 'RETURN');
    assert.equal(primary('RETURN', 'THROW'), 'THROW');
    assert.equal(primary('RETURN', 'PROPAGATE'), 'RETURN');
    assert.equal(primary('CONTINUE', 'BREAK'), 'BREAK');
    assert.equal(primary('AWAIT', 'FINALLY'), 'FINALLY');
});

test('exits: every real exit outranks every suspension point', () => {
    const suspensions = EXIT_KIND_ORDER.filter((kind) => EXIT_KINDS[kind].isSuspension);
    assert.deepEqual(suspensions, ['YIELD', 'AWAIT']);
    for (const suspension of suspensions) {
        for (const kind of EXIT_KIND_ORDER.filter((candidate) => !EXIT_KINDS[candidate].isSuspension)) {
            assert.equal(primary(suspension, kind), kind);
        }
    }
});

test('exits: the first of equally severe exits is the primary one', () => {
    const [marker] = groupExitPoints([exit(0, 9, 'PROPAGATE', 'b()?'), exit(0, 4, 'PROPAGATE', 'a()?')], true);
    assert.equal(marker?.primary.label, 'a()?');
});

test('exits: suspension points can be excluded', () => {
    const markers = groupExitPoints([exit(0, 0, 'AWAIT'), exit(1, 10, 'YIELD'), exit(1, 20, 'RETURN')], false);
    assert.deepEqual(markers.map((marker) => [marker.line, marker.exits.map(({ kind }) => kind)]), [[1, ['RETURN']]]);
});

test('exits: sorts by offset, then by kind', () => {
    const exits = [exit(0, 5, 'AWAIT'), exit(0, 5, 'RETURN'), exit(0, 1, 'YIELD')];
    assert.deepEqual(exits.sort(compareExitPoints).map(({ kind }) => kind), ['YIELD', 'RETURN', 'AWAIT']);
});

test('exits: the tooltip lists all exits literally and drops exact duplicates', () => {
    const tooltip = exitTooltip([
        exit(0, 0, 'RETURN', 'return Vec<&str>'),
        exit(0, 5, 'PROPAGATE', 'read()?'),
        exit(0, 9, 'PROPAGATE', 'read()?'),
        exit(0, 12, 'THROW', 'throw `a`'),
    ]);
    assert.equal(tooltip, '**Early return** `return Vec<&str>`  \n**Propagates error** `read()?`  \n**Throws** `` throw `a` ``');
});

test('exits: every kind has a light and a dark icon', () => {
    for (const path of EXIT_KIND_ORDER.flatMap((kind) => [exitIconPath(kind, 'light'), exitIconPath(kind, 'dark')])) {
        assert.ok(existsSync(join(EXTENSION_ROOT, path)), path);
    }
});

test('exits: labels are collapsed and clipped', () => {
    assert.equal(exitLabel('return\n    a  + b'), 'return a + b');
    assert.equal(exitLabel(`return ${'x'.repeat(80)}`), `return ${'x'.repeat(52)}…`);
});
