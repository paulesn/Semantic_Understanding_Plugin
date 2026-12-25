import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { describeForParity } from './paritySupport.ts';
import { LANGUAGES } from '../../src/languages/registry.ts';

/**
 * Golden files shared with the JetBrains plugin. They are generated from its PSI extractors
 * (`PARITY_UPDATE=1 ./gradlew test` in `jetbrains/`), so a mismatch means the two products disagree.
 */
const ROOT = join(import.meta.dirname, '..', '..', '..', 'testdata', 'parity');

for (const language of LANGUAGES) {
    const directory = join(ROOT, language.id);
    const sources = readdirSync(directory).filter((name) => !name.endsWith('.expected.json')).sort();

    test(`${language.id}: golden files exist`, () => assert.ok(sources.length > 0));

    for (const name of sources) {
        test(`${language.id}: ${name} matches the JetBrains plugin`, async () => {
            const text = readFileSync(join(directory, name), 'utf8');
            const expected: unknown = JSON.parse(readFileSync(join(directory, `${name.replace(/\.[^.]+$/, '')}.expected.json`), 'utf8'));
            assert.deepEqual(await describeForParity(language, name, text), expected);
        });
    }
}
