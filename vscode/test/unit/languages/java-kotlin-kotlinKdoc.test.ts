import assert from 'node:assert/strict';
import { test } from 'node:test';
import { kdocFacts } from '../../../src/languages/kotlin/kdocTags.ts';
import { trimIndent } from '../textSupport.ts';

test('kotlin: every descriptive tag of KDoc becomes a fact in source order', () => {
    const kdoc = trimIndent(`
        /**
         * Prose is the card's description, not a fact.
         *
         * @param id the user id
         * @property name display name
         * @return the user
         * @throws NotFoundException if there is none
         * @exception IOException on network errors
         */
    `);
    assert.deepEqual(kdocFacts(kdoc), [
        'Parameter id: the user id',
        'Property name: display name',
        'Returns the user',
        'Throws NotFoundException: if there is none',
        'Throws IOException: on network errors',
    ]);
});

test('kotlin: a tag of KDoc goes on until the next one', () => {
    const kdoc = trimIndent(`
        /**
         * @param id the user id,
         *   as issued by the server
         *
         * @return the user
         */
    `);
    assert.deepEqual(kdocFacts(kdoc), ['Parameter id: the user id, as issued by the server', 'Returns the user']);
});

test('kotlin: other tags of KDoc are skipped together with their text', () => {
    const kdoc = trimIndent(`
        /**
         * @see Repository
         * for details
         * @param id the user id
         * @since 1.2
         */
    `);
    assert.deepEqual(kdocFacts(kdoc), ['Parameter id: the user id']);
});

test('kotlin: bracketed subjects, missing text, and single-line KDoc', () => {
    assert.deepEqual(kdocFacts('/** @param[id] the user id */'), ['Parameter id: the user id']);
    assert.deepEqual(kdocFacts('/** @throws IOException */'), ['Throws IOException']);
    assert.deepEqual(kdocFacts('/** @return */'), []);
    assert.deepEqual(kdocFacts('/** Mentions user@param in prose. */'), []);
});
