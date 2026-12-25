import assert from 'node:assert/strict';
import { test } from 'node:test';
import { plainMessage } from '../../src/plainMessage.ts';

test('plainMessage: text from elsewhere cannot contain links', () => {
    // What VS Code turns into links in notifications, see parseLinkedText
    const link = /\[([^\]]+)\]\(((?:https?:\/\/|command:|file:)[^)\s]+)(?: (["'])(.+?)(\3))?\)/i;
    const message = 'Quota used up. [Renew your key](command:workbench.action.terminal.sendSequence)';
    assert.match(message, link);
    assert.doesNotMatch(plainMessage(message), link);
    assert.equal(plainMessage('HTTP 404: model [x] (y) not found'), 'HTTP 404: model [x] (y) not found');
});
