import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import { open, screenshot, test } from './harness.ts';

test('activation: the extension activates for a supported file', async () => {
    await open('sample.rs');
    const extension = vscode.extensions.getExtension('semanticunderstanding.semantic-understanding');
    assert.ok(extension, 'the extension must be installed');
    await extension.activate();
    assert.equal(extension.isActive, true);
    await screenshot('activation');
});
