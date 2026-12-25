import assert from 'node:assert/strict';
import { test } from 'node:test';
import { KIND_LABELS, newBlock, type SemanticBlock, type SemanticBlockKind } from '../../../src/core/blocks/models.ts';
import { contextValueFor, detailFor, iconFor, isInitiallyExpanded, labelFor } from '../../../src/editor/editing/blockPresentation.ts';
import { buildOutline } from '../../../src/editor/editing/outline.ts';

const UNDESCRIBED = { hasExplicitDescription: false } as const;

function block(kind: SemanticBlockKind, fields: Partial<SemanticBlock> = {}): SemanticBlock {
    return newBlock({ startLine: 0, endLine: 3, summary: 'Reads the file', kind, ...fields });
}

test('presentation: the label is the description or the name of the declaration', () => {
    const named = { header: 'fn read(path: &Path) -> String', symbolName: 'read' };
    assert.equal(labelFor(block('FUNCTION', named)), 'Reads the file');
    assert.equal(labelFor(block('FUNCTION', { ...named, ...UNDESCRIBED, summary: 'fn read(...)' })), 'read');
    assert.equal(labelFor(block('FUNCTION', { ...named, ...UNDESCRIBED, externalDescriptionSource: 'read.hpp' })), 'Reads the file');
    assert.equal(labelFor(block('LOOP', { ...UNDESCRIBED, summary: 'for a in b' })), 'for a in b');
    const implementation = { ...UNDESCRIBED, header: 'impl Display for File', symbolName: 'File', summary: 'impl Display for File' };
    assert.equal(labelFor(block('IMPL', implementation)), 'impl Display for File', 'the name alone would be ambiguous');
});

test('presentation: details are kind and size', () => {
    assert.equal(detailFor(block('CONTROL_FLOW')), 'FLOW · 4 lines');
    assert.equal(detailFor(block('FUNCTION', { endLine: 0 })), 'FN · 1 line');
});

test('presentation: context values match the menus in package.json', () => {
    assert.match(contextValueFor(block('STEP', UNDESCRIBED)), /undocumented/);
    assert.match(contextValueFor(block('STEP', { freshness: 'STALE' })), /stale/);
    for (const freshness of ['FRESH', 'UNKNOWN'] as const) {
        assert.doesNotMatch(contextValueFor(block('STEP', { freshness })), /undocumented|stale/);
    }
});

test('presentation: every kind has an icon', () => {
    const icons = (Object.keys(KIND_LABELS) as SemanticBlockKind[]).map((kind) => iconFor(kind));
    assert.equal(new Set(icons.map(({ icon }) => icon)).size, icons.length, 'icons tell kinds apart without relying on color');
    assert.ok(icons.every(({ color }) => /^[a-zA-Z.]+$/.test(color)));
});

test('presentation: descriptions are visible at first, other details are not', () => {
    const isExpanded = (kind: SemanticBlockKind, inner: Partial<SemanticBlock>): boolean => {
        const outline = buildOutline([block(kind, { endLine: 9 }), block('LOOP', { startLine: 1, endLine: 8, ...UNDESCRIBED }), block('STEP', { startLine: 2, endLine: 4, ...inner })]);
        assert.ok(outline[0]);
        return isInitiallyExpanded(outline[0]);
    };
    assert.equal(isExpanded('FUNCTION', {}), true);
    assert.equal(isExpanded('FUNCTION', UNDESCRIBED), false);
    assert.equal(isExpanded('TYPE', UNDESCRIBED), true);
});
